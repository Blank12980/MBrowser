package app.mbrowser.engine.book

import androidx.annotation.StringRes
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable
data class BookBookmark(
    val id: String,
    val sectionIndex: Int,
    val sectionTitle: String,
    val paragraphIndex: Int,
    val excerpt: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

enum class BookNoteColor(
    val wire: String,
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    ACCENT("accent", R.string.doc_note_accent, "Highlight"),
    WARNING("warning", R.string.doc_note_warning, "Important"),
    POSITIVE("positive", R.string.doc_note_positive, "Idea"),
    PRIVATE("private", R.string.doc_note_private, "Private");

    val label: String
        get() = docStr(labelRes, fallbackLabel)

    companion object {
        fun fromWire(wire: String): BookNoteColor =
            entries.firstOrNull { it.wire == wire } ?: ACCENT
    }
}

@Serializable
data class BookNote(
    val id: String,
    val sectionIndex: Int,
    val sectionTitle: String,
    val paragraphIndex: Int,
    val quote: String,
    val noteText: String,
    val colorTag: String = "accent",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class BookReadingState(
    val bookId: String,
    val bookTitle: String = "",
    val lastSectionIndex: Int = 0,
    val lastParagraphIndex: Int = 0,
    val lastScrollOffsetPx: Int = 0,
    val overallProgressFraction: Float = 0f,
    val lastAudioSectionIndex: Int = 0,
    val lastAudioChunkIndex: Int = 0,
    val lastAudioPositionMs: Long = 0L,
    val lastAudioSpeed: Float = 1.0f,
    val hasSavedAudioPosition: Boolean = false,
    val lastTtsModelId: String? = null,
    val lastVoiceEntityId: String? = null,
    val bookmarks: List<BookBookmark> = emptyList(),
    val notes: List<BookNote> = emptyList(),
    val updatedAtMs: Long = 0L,
)

private const val BOOK_ID_HASH_BYTES = 8
private const val FINGERPRINT_SECTION_LIMIT = 8
private const val FINGERPRINT_EDGE_CHARS = 64
private const val FINGERPRINT_PARA_SAMPLE = 4

private fun sectionSampleText(sec: DocumentSection): String {
    val direct = sec.text.trim()
    if (direct.isNotEmpty()) return direct
    val head = sec.paragraphs.take(FINGERPRINT_PARA_SAMPLE).joinToString("|") { it.text.trim() }
    val tail = if (sec.paragraphs.size > FINGERPRINT_PARA_SAMPLE) {
        sec.paragraphs.takeLast(FINGERPRINT_PARA_SAMPLE).joinToString("|") { it.text.trim() }
    } else ""
    return if (tail.isEmpty()) head else "$head|$tail"
}

fun computeBookContentFingerprint(doc: LocalDocument): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("sec:${doc.sections.size};".toByteArray(Charsets.UTF_8))
    for (sec in doc.sections.take(FINGERPRINT_SECTION_LIMIT)) {
        val sample = sectionSampleText(sec)
        val head = sample.take(FINGERPRINT_EDGE_CHARS)
        val tail = if (sample.length > FINGERPRINT_EDGE_CHARS) sample.takeLast(FINGERPRINT_EDGE_CHARS) else ""
        digest.update("${sec.title.trim()}|${sec.charCount}|$head|$tail\n".toByteArray(Charsets.UTF_8))
    }
    return digest.digest().take(BOOK_ID_HASH_BYTES).joinToString("") { "%02x".format(it) }
}

fun computeBookId(
    docName: String,
    sourcePathOrUri: String? = null,
    bookTitle: String? = null,
    totalChars: Int = 0,
    bookAuthors: List<String> = emptyList(),
    contentFingerprint: String? = null,
): String {
    val cleanTitle = bookTitle?.trim().orEmpty()
    val cleanAuthors = bookAuthors.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
    val cleanFingerprint = contentFingerprint?.trim().orEmpty()
    val seed = buildString {
        when {
            cleanTitle.isNotEmpty() && totalChars > 0 -> append("title:$cleanTitle|chars:$totalChars")
            totalChars > 0 -> append("name:${docName.trim()}|chars:$totalChars")
            !sourcePathOrUri.isNullOrBlank() -> append("src:${sourcePathOrUri.trim()}|name:${docName.trim()}")
            else -> append("name:${docName.trim()}")
        }
        if (cleanAuthors.isNotEmpty()) append("|authors:$cleanAuthors")
        if (cleanFingerprint.isNotEmpty()) append("|fp:$cleanFingerprint")
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
    return digest.take(BOOK_ID_HASH_BYTES).joinToString("") { "%02x".format(it) }
}

fun resolveBookStateId(
    doc: LocalDocument,
    source: LocalDocumentSource,
    store: BookStateStore,
    totalChars: Int,
): String {
    val meta = doc.bookMeta
    val srcKey = source.path ?: source.uri?.toString()
    val primaryId = computeBookId(
        docName = source.name,
        sourcePathOrUri = srcKey,
        bookTitle = meta?.title,
        totalChars = totalChars,
        bookAuthors = meta?.authors.orEmpty(),
        contentFingerprint = computeBookContentFingerprint(doc),
    )
    val legacyIds = listOf(
        computeBookId(source.name, srcKey, meta?.title, totalChars),
        computeBookId(source.name, srcKey, null, 0),
    )
    return store.resolveExistingBookId(primaryId, legacyIds)
}

/**
 * Atomic JSON persistence for per-book reading progress, audio position, bookmarks, and notes.
 */
class BookStateStore(private val baseDir: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun fileFor(bookId: String): File {
        val safeId = bookId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        if (!baseDir.exists()) baseDir.mkdirs()
        return File(baseDir, "$safeId.json")
    }

    @Synchronized
    fun resolveExistingBookId(primaryId: String, legacyIds: List<String>): String {
        if (fileFor(primaryId).isFile) return primaryId
        return legacyIds.firstOrNull { it.isNotBlank() && fileFor(it).isFile } ?: primaryId
    }

    @Synchronized
    fun load(bookId: String, defaultTitle: String = ""): BookReadingState {
        val file = fileFor(bookId)
        if (!file.isFile) return BookReadingState(bookId = bookId, bookTitle = defaultTitle)
        return runCatching {
            json.decodeFromString<BookReadingState>(file.readText(Charsets.UTF_8))
        }.getOrElse {
            BookReadingState(bookId = bookId, bookTitle = defaultTitle)
        }
    }

    @Synchronized
    fun save(state: BookReadingState) {
        val file = fileFor(state.bookId)
        val tmp = File(baseDir, "${file.name}.tmp")
        val payload = json.encodeToString(state.copy(updatedAtMs = System.currentTimeMillis()))
        tmp.writeText(payload, Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(payload, Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun exportNotesAsMarkdown(
        bookTitle: String,
        authors: List<String>,
        notes: List<BookNote>,
    ): String = buildString {
        append("# ").append(bookTitle.ifBlank { docStr(R.string.doc_notes_export_title, "Book notes") }).append('\n')
        if (authors.isNotEmpty()) {
            append(docStr(R.string.doc_notes_export_authors, "**Authors:** "))
                .append(authors.joinToString(", "))
                .append('\n')
        }
        append('\n')
        if (notes.isEmpty()) {
            append(docStr(R.string.doc_notes_export_empty, "_No notes yet._")).append('\n')
            return@buildString
        }
        val sorted = notes.sortedWith(compareBy<BookNote> { it.sectionIndex }.thenBy { it.paragraphIndex }.thenBy { it.createdAtMs })
        for (note in sorted) {
            val tagLabel = BookNoteColor.fromWire(note.colorTag).label
            val chapterLabel = note.sectionTitle.ifBlank {
                docStr(R.string.doc_chapter_num, "Chapter %1\$d", note.sectionIndex + 1)
            }
            append("## ").append(chapterLabel).append(" · ").append(tagLabel).append('\n')
            if (note.quote.isNotBlank()) {
                append("> ").append(note.quote.replace("\n", "\n> ")).append("\n\n")
            }
            if (note.noteText.isNotBlank()) {
                append(note.noteText.trim()).append("\n\n")
            }
        }
    }.trim()
}
