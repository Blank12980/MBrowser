package app.mbrowser.engine

import org.xmlpull.v1.XmlPullParser
import java.nio.charset.Charset
import app.mbrowser.engine.documents.R
import java.util.Locale

private class RtfDecoderState {
    val out = StringBuilder()
    val hexBytes = java.io.ByteArrayOutputStream()
    var charset: Charset = Charset.forName("windows-1251")
    val ucStack = ArrayDeque<Int>().apply { addLast(1) }
    var skipGroups = 0
    var groupDepth = 0
    var skipBytesAfterUnicode = 0

    fun flushHex() {
        if (hexBytes.size() > 0) {
            if (skipGroups == 0) out.append(hexBytes.toByteArray().toString(charset))
            hexBytes.reset()
        }
    }
}

fun readRtfText(bytes: ByteArray): String {
    val src = bytes.toString(Charsets.ISO_8859_1)
    val st = RtfDecoderState()
    var i = 0
    while (i < src.length && st.out.length < MAX_TEXT) {
        i = when (val ch = src[i]) {
            '{' -> stepRtfOpenGroup(st, i)
            '}' -> stepRtfCloseGroup(st, i)
            '\\' -> stepRtfBackslash(src, i + 1, st)
            '\r', '\n' -> i + 1
            else -> stepRtfPlainChar(ch, st, i)
        }
    }
    st.flushHex()
    return st.out.toString().replace(Regex("""\n{3,}"""), "\n\n").trim()
}

private fun stepRtfOpenGroup(st: RtfDecoderState, index: Int): Int {
    st.flushHex()
    st.skipBytesAfterUnicode = 0
    if (st.groupDepth < MAX_RTF_GROUP_DEPTH) {
        st.groupDepth++
        st.ucStack.addLast(st.ucStack.lastOrNull() ?: 1)
    }
    if (st.skipGroups > 0) st.skipGroups++
    return index + 1
}

private fun stepRtfCloseGroup(st: RtfDecoderState, index: Int): Int {
    st.flushHex()
    st.skipBytesAfterUnicode = 0
    if (st.ucStack.size > 1) st.ucStack.removeLast()
    if (st.skipGroups > 0) st.skipGroups--
    if (st.groupDepth > 0) st.groupDepth--
    return index + 1
}

private fun stepRtfPlainChar(ch: Char, st: RtfDecoderState, index: Int): Int {
    st.flushHex()
    if (st.skipBytesAfterUnicode > 0) {
        st.skipBytesAfterUnicode--
    } else if (st.skipGroups == 0) {
        st.out.append(ch)
    }
    return index + 1
}

private fun stepRtfBackslash(src: String, start: Int, st: RtfDecoderState): Int {
    if (start >= src.length) return start
    val next = src[start]
    return when {
        next == '\\' || next == '{' || next == '}' -> {
            st.flushHex()
            if (st.skipBytesAfterUnicode > 0) st.skipBytesAfterUnicode-- else if (st.skipGroups == 0) st.out.append(next)
            start + 1
        }
        next == '\'' -> stepRtfHexEscape(src, start, st)
        next == '*' || next == '~' || next == '_' || next == '-' || next == '\r' || next == '\n' ->
            stepRtfSpecialEscape(next, start, st)
        next.isLetter() -> stepRtfControlWord(src, start, st)
        else -> {
            st.flushHex()
            start + 1
        }
    }
}

private fun stepRtfHexEscape(src: String, start: Int, st: RtfDecoderState): Int {
    if (start + 2 >= src.length) return start + 1
    val c1 = src[start + 1]
    val c2 = src[start + 2]
    if (!c1.isHexDigit() || !c2.isHexDigit()) {
        // Malformed \' escape: consume only \' so adjacent '{' or '}' cannot desync group depth.
        return start + 1
    }
    val hex = src.substring(start + 1, start + RTF_HEX_TOKEN_STEP).toInt(LOCAL_DOC_HEX_RADIX)
    if (st.skipBytesAfterUnicode > 0) {
        st.skipBytesAfterUnicode--
    } else if (st.skipGroups == 0) {
        st.hexBytes.write(hex)
    }
    return start + RTF_HEX_TOKEN_STEP
}

private fun stepRtfSpecialEscape(next: Char, start: Int, st: RtfDecoderState): Int {
    st.flushHex()
    when (next) {
        '*' -> if (st.skipGroups == 0) st.skipGroups = 1
        '~' -> if (st.skipGroups == 0) st.out.append(' ')
        '_' -> if (st.skipGroups == 0) st.out.append('-')
        '\r', '\n' -> if (st.skipGroups == 0) st.out.append('\n')
    }
    return start + 1
}

private fun stepRtfControlWord(src: String, start: Int, st: RtfDecoderState): Int {
    st.flushHex()
    var i = start
    while (i < src.length && src[i].isLetter()) i++
    val word = src.substring(start, i)
    var sign = 1
    var hasParam = false
    var param = 0
    if (i < src.length && (src[i] == '-' || src[i].isDigit())) {
        hasParam = true
        if (src[i] == '-') {
            sign = -1
            i++
        }
        val numStart = i
        while (i < src.length && src[i].isDigit()) i++
        param = (src.substring(numStart, i).toIntOrNull() ?: 0) * sign
    }
    if (i < src.length && src[i] == ' ') i++
    applyRtfControlWord(word, hasParam, param, st)
    return i
}

private fun applyRtfControlWord(word: String, hasParam: Boolean, param: Int, st: RtfDecoderState) {
    when (word) {
        "ansicpg" -> if (hasParam) {
            st.charset = when (param) {
                RTF_CP_CYRILLIC -> Charset.forName("windows-1251")
                RTF_CP_LATIN1 -> Charset.forName("windows-1252")
                RTF_CP_UTF8 -> Charsets.UTF_8
                else -> runCatching { Charset.forName("windows-$param") }.getOrDefault(st.charset)
            }
        }
        "uc" -> if (hasParam && st.ucStack.isNotEmpty()) {
            st.ucStack[st.ucStack.lastIndex] = param.coerceIn(0, RTF_MAX_UC_SKIP)
        }
        "u" -> if (hasParam) {
            val code = if (param < 0) param + RTF_SIGNED_U16_WRAP else param
            if (st.skipGroups == 0 && code in 1..RTF_MAX_CHAR_CODE) st.out.append(code.toChar())
            st.skipBytesAfterUnicode = st.ucStack.lastOrNull() ?: 1
        }
        else -> applyRtfSymbolWord(word, st)
    }
}

private fun applyRtfSymbolWord(word: String, st: RtfDecoderState) {
    if (word.lowercase(Locale.ROOT) in rtfIgnoredDestinations) {
        if (st.skipGroups == 0) st.skipGroups = 1
        return
    }
    if (st.skipGroups != 0) return
    val mapped = when (word) {
        "par", "line" -> '\n'
        "tab" -> '\t'
        "emdash" -> '—'
        "endash" -> '–'
        "bullet" -> '•'
        "lquote" -> '‘'
        "rquote" -> '’'
        "ldblquote" -> '«'
        "rdblquote" -> '»'
        else -> null
    }
    if (mapped != null) st.out.append(mapped)
}

internal fun odfSectionsWithMeta(
    data: ByteArray,
    ext: String,
    entries: Map<String, ByteArray>,
): Triple<List<DocumentSection>, Boolean, Boolean> {
    if (ext == "odt") {
        val sections = paragraphText(
            data,
            setOf("h", "p", "list-item"),
            skipSubtrees = setOf("annotation", "deletion"),
        ).chunked(DOC_SECTION_CHUNK_CHARS).map { DocumentSection("", it) }
        return Triple(sections, false, false)
    }
    val state = OdfParseState(ext = ext, sectionTag = if (ext == "ods") "table" else "page")
    elements(data) { tag, event ->
        when (event) {
            XmlPullParser.START_TAG -> state.handleStartTag(tag)
            XmlPullParser.TEXT -> state.handleText(tag.text)
            XmlPullParser.END_TAG -> state.handleEndTag(tag.name)
        }
    }
    val hasUnsupported = state.hasFormulas || entries.keys.any {
        it.startsWith("Object ") || it.startsWith("Pictures/") || it == "styles.xml"
    }
    return Triple(state.sections, state.truncated, hasUnsupported)
}

private class OdfParseState(
    val ext: String,
    val sectionTag: String,
    var title: String? = null,
    val text: StringBuilder = StringBuilder(),
    val cell: StringBuilder = StringBuilder(),
    var row: MutableList<String> = mutableListOf(),
    var rows: MutableList<List<String>> = mutableListOf(),
    var rowRepeat: Int = 1,
    var colRepeat: Int = 1,
    var inCell: Boolean = false,
    var pendingBlankRows: Int = 0,
    var charsUsed: Int = 0,
    var truncated: Boolean = false,
    var hasFormulas: Boolean = false,
    val sections: MutableList<DocumentSection> = mutableListOf(),
) {
    fun handleStartTag(tag: XmlPullParser) {
        when (tag.name) {
            sectionTag -> {
                val fallbackOdfTitle = if (ext == "ods") {
                    docStr(R.string.doc_doc_sheet_num, "Sheet %1\$d", sections.size + 1)
                } else {
                    docStr(R.string.doc_doc_slide_num, "Slide %1\$d", sections.size + 1)
                }
                title = tag.attr("name") ?: fallbackOdfTitle
                rows = mutableListOf()
                pendingBlankRows = 0
                text.clear()
            }
            "table-row" -> {
                row = mutableListOf()
                val rawRepeat = tag.attr("number-rows-repeated")?.toIntOrNull() ?: 1
                if (rawRepeat > MAX_ROWS) truncated = true
                rowRepeat = rawRepeat.coerceIn(1, MAX_ROWS)
            }
            "table-cell", "covered-table-cell" -> {
                inCell = true
                cell.clear()
                if (tag.attr("formula") != null) hasFormulas = true
                val rawColRepeat = tag.attr("number-columns-repeated")?.toIntOrNull() ?: 1
                if (rawColRepeat > MAX_COLUMNS) truncated = true
                colRepeat = rawColRepeat.coerceIn(1, MAX_COLUMNS)
            }
        }
    }

    fun handleText(chunk: String) {
        if (title == null) return
        if (inCell && cell.appendClamped(chunk, MAX_CELL_TEXT_CHARS)) truncated = true
        if (ext == "odp" && text.appendClamped(chunk, MAX_TEXT)) truncated = true
    }

    fun handleEndTag(tagName: String) {
        when (tagName) {
            sectionTag -> {
                // Skip trailing blank rowRepeat padding emitted by LibreOffice/Calc.
                title?.let { sections.add(DocumentSection(it, text.toString().trim(), rows)) }
                title = null
                pendingBlankRows = 0
            }
            "table-cell", "covered-table-cell" -> {
                inCell = false
                val cellText = cell.toString().trim()
                val repeats = minOf(colRepeat, MAX_COLUMNS - row.size)
                if (repeats < colRepeat) truncated = true
                repeat(repeats) {
                    val room = MAX_SPREADSHEET_TOTAL_CHARS - charsUsed
                    if (room <= 0) {
                        if (cellText.isNotEmpty()) truncated = true
                        row.add("")
                    } else {
                        val clamped = if (cellText.length > room) {
                            truncated = true
                            cellText.take(room)
                        } else cellText
                        row.add(clamped)
                        charsUsed += clamped.length
                    }
                }
            }
            "p", "h" -> if (ext == "odp" && title != null) text.append('\n')
            "table-row" -> {
                val isRowEmpty = row.all { it.isEmpty() }
                if (isRowEmpty) {
                    pendingBlankRows = (pendingBlankRows + rowRepeat).coerceAtMost(MAX_ROWS)
                } else {
                    val flushBlanks = minOf(pendingBlankRows, (MAX_ROWS - rows.size).coerceAtLeast(0))
                    repeat(flushBlanks) { rows.add(emptyList()) }
                    pendingBlankRows = 0
                    val repeats = minOf(rowRepeat, (MAX_ROWS - rows.size).coerceAtLeast(0))
                    if (repeats < rowRepeat) truncated = true
                    repeat(repeats) {
                        val rowLen = row.sumOf { it.length }
                        if (charsUsed + rowLen <= MAX_SPREADSHEET_TOTAL_CHARS) {
                            rows.add(row.toList())
                            charsUsed += rowLen
                        } else {
                            truncated = true
                        }
                    }
                }
            }
        }
    }
}

internal fun readPalmBook(bytes: ByteArray): String {
    fun u16(i: Int) = ((bytes[i].toInt() and PALM_BYTE_MASK) shl SHIFT_8) or (bytes[i + 1].toInt() and PALM_BYTE_MASK)
    fun u32(i: Int) = (u16(i) shl SHIFT_16) or u16(i + 2)
    check(bytes.size >= MOBI_HEADER_MIN_BYTES) { docStr(R.string.doc_mobi_bad_hdr, "Corrupted MOBI header") }
    val records = u16(MOBI_RECORDS_COUNT_OFFSET)
    val tableEnd = MOBI_RECORDS_TABLE_OFFSET + MOBI_RECORD_ENTRY_BYTES * records
    check(records >= 2 && tableEnd <= bytes.size) { docStr(R.string.doc_mobi_bad_table, "Corrupted MOBI record table") }
    val header = u32(MOBI_RECORDS_TABLE_OFFSET)
    check(header in tableEnd..(bytes.size - MOBI_HEADER_MIN_TRAIL)) {
        docStr(R.string.doc_mobi_bad_hdr, "Corrupted MOBI header")
    }
    val compression = u16(header)
    val targetLength = u32(header + MOBI_TARGET_LEN_OFFSET)
    val dataRecords = u16(header + MOBI_DATA_RECORDS_OFFSET)
    check(u16(header + MOBI_DRM_OFFSET) == 0) { docStr(R.string.doc_mobi_drm, "Book is DRM-protected") }
    check(compression == MOBI_PLAIN_COMPRESSION || compression == MOBI_PALMDOC_COMPRESSION) {
        docStr(R.string.doc_mobi_compression, "This MOBI compression type is not yet supported")
    }
    check(dataRecords in 1 until records && targetLength in 1..MAX_ENTRY) {
        docStr(R.string.doc_mobi_corrupt, "MOBI book is corrupted or too large")
    }
    val extraDataFlags = readMobiExtraDataFlags(bytes, header, ::u16, ::u32)
    val data = decodePalmRecords(bytes, header, records, dataRecords, targetLength, compression, extraDataFlags, ::u16, ::u32)
    val isCp1252 = header + MOBI_ENCODING_CHECK_LEN <= bytes.size && u32(header + MOBI_ENCODING_OFFSET) == RTF_CP_LATIN1
    val encoding = if (isCp1252) Charset.forName("windows-1252") else Charsets.UTF_8
    return readableHtmlText(data.toString(encoding))
}

private fun decodePalmRecords(
    bytes: ByteArray,
    header: Int,
    records: Int,
    dataRecords: Int,
    targetLength: Int,
    compression: Int,
    extraDataFlags: Int,
    u16: (Int) -> Int,
    u32: (Int) -> Int,
): ByteArray {
    val output = java.io.ByteArrayOutputStream(targetLength)
    var index = 1
    while (index <= dataRecords && output.size() < targetLength) {
        val start = u32(MOBI_RECORDS_TABLE_OFFSET + MOBI_RECORD_ENTRY_BYTES * index)
        val rawEnd = if (index + 1 < records) {
            u32(MOBI_RECORDS_TABLE_OFFSET + MOBI_RECORD_ENTRY_BYTES * (index + 1))
        } else {
            bytes.size
        }
        check(start in header until rawEnd && rawEnd <= bytes.size)
        val end = stripMobiExtraDataEnd(bytes, start, rawEnd, extraDataFlags)
        if (end > start) {
            val room = targetLength - output.size()
            val record = if (compression == MOBI_PLAIN_COMPRESSION) {
                bytes.copyOfRange(start, minOf(end, start + room))
            } else {
                inflatePalmDoc(bytes, start, end, minOf(room, u16(header + MOBI_RECORD_SIZE_OFFSET).coerceAtLeast(MOBI_MIN_RECORD_BUF)))
            }
            output.write(record)
        }
        index++
    }
    return output.toByteArray()
}

private const val MOBI_MAGIC_OFFSET = 16
private const val MOBI_HEADER_LEN_OFFSET = 20
private const val MOBI_EXTRA_FLAGS_OFFSET = 242
private const val MOBI_EXTRA_FLAGS_END_OFFSET = 244
private const val MOBI_EXTRA_FLAGS_MIN_LEN = 228
private const val MOBI_TRAIL_CONTINUATION_MASK = 0x80
private const val MOBI_TRAIL_VALUE_MASK = 0x7F
private const val MOBI_TRAIL_SHIFT = 7
private const val MOBI_TRAIL_MAX_BYTES = 4

private fun readMobiExtraDataFlags(
    bytes: ByteArray,
    header: Int,
    u16: (Int) -> Int,
    u32: (Int) -> Int,
): Int {
    val hasMagic = header + MOBI_EXTRA_FLAGS_END_OFFSET <= bytes.size &&
        bytes[header + MOBI_MAGIC_OFFSET] == 'M'.code.toByte() &&
        bytes[header + MOBI_MAGIC_OFFSET + 1] == 'O'.code.toByte() &&
        bytes[header + MOBI_MAGIC_OFFSET + 2] == 'B'.code.toByte() &&
        bytes[header + MOBI_MAGIC_OFFSET + 3] == 'I'.code.toByte()
    return if (hasMagic && u32(header + MOBI_HEADER_LEN_OFFSET) >= MOBI_EXTRA_FLAGS_MIN_LEN) {
        u16(header + MOBI_EXTRA_FLAGS_OFFSET)
    } else 0
}

private fun stripMobiExtraDataEnd(bytes: ByteArray, start: Int, rawEnd: Int, flags: Int): Int {
    if (flags == 0) return rawEnd
    var end = rawEnd
    for (bitIdx in 15 downTo 1) {
        if ((flags and (1 shl bitIdx)) != 0 && end > start) {
            end = trimTrailingVarIntEntry(bytes, start, end)
        }
    }
    if ((flags and 1) != 0 && end > start) {
        val overlap = (bytes[end - 1].toInt() and 0x03) + 1
        end = (end - overlap).coerceAtLeast(start)
    }
    return end
}

private fun trimTrailingVarIntEntry(bytes: ByteArray, start: Int, rawEnd: Int): Int {
    var size = 0
    var shift = 0
    var pos = rawEnd
    var count = 0
    while (pos > start && count < MOBI_TRAIL_MAX_BYTES) {
        val b = bytes[--pos].toInt() and PALM_BYTE_MASK
        size = size or ((b and MOBI_TRAIL_VALUE_MASK) shl shift)
        shift += MOBI_TRAIL_SHIFT
        count++
        if ((b and MOBI_TRAIL_CONTINUATION_MASK) != 0) break
    }
    return if (size in 1..(rawEnd - start)) rawEnd - size else rawEnd
}

private fun inflatePalmDoc(input: ByteArray, start: Int, end: Int, max: Int): ByteArray {
    val result = ByteArray(max)
    var read = start
    var written = 0
    fun push(byte: Int) { if (written < max) result[written++] = byte.toByte() }
    while (read < end && written < max) {
        when (val code = input[read++].toInt() and PALM_BYTE_MASK) {
            in 1..PALM_LITERAL_RANGE_END -> {
                check(read + code <= end)
                repeat(code) { push(input[read++].toInt()) }
            }
            in PALM_BACKREF_START..PALM_BACKREF_END -> {
                check(read < end)
                val pair = (code shl SHIFT_8) or (input[read++].toInt() and PALM_BYTE_MASK)
                val distance = (pair and PALM_DIST_MASK) shr PALM_DIST_SHIFT
                check(distance in 1..written)
                repeat((pair and PALM_LEN_MASK) + PALM_MIN_COPY_LEN) { push(result[written - distance].toInt()) }
            }
            in PALM_SPACE_PAIR_START..PALM_SPACE_PAIR_END -> {
                push(PALM_ASCII_SPACE)
                push(code xor PALM_BACKREF_START)
            }
            else -> push(code)
        }
    }
    return result.copyOf(written)
}
