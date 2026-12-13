package app.mbrowser.engine

import app.mbrowser.engine.ocr.NormalizedRect
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

private const val PDF_ID_HASH_BYTES = 8
private const val DEFAULT_STROKE_WIDTH_NORM = 0.0045f
private const val TYPE_HIGHLIGHT = "highlight"
private const val TYPE_INK = "ink"
private const val TYPE_NOTE = "note"

@Serializable
data class PdfBookmark(
    val id: String,
    val pageIndex: Int,
    val label: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class StoredPdfAnnotation(
    val type: String,
    val pageIndex: Int,
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
    val argb: Int = 0,
    val strokeWidthNorm: Float = DEFAULT_STROKE_WIDTH_NORM,
    val points: List<Float> = emptyList(),
    val nx: Float = 0f,
    val ny: Float = 0f,
    val text: String = "",
)

@Serializable
data class PdfReadingState(
    val pdfId: String,
    val title: String = "",
    val lastPageIndex: Int = 0,
    val totalPages: Int = 0,
    val bookmarks: List<PdfBookmark> = emptyList(),
    val annotations: List<StoredPdfAnnotation> = emptyList(),
    val updatedAtMs: Long = 0L,
)

fun PdfAnnotation.toStored(): StoredPdfAnnotation = when (this) {
    is PdfAnnotation.Highlight -> StoredPdfAnnotation(
        type = TYPE_HIGHLIGHT,
        pageIndex = pageIndex,
        left = rect.left,
        top = rect.top,
        right = rect.right,
        bottom = rect.bottom,
        argb = argb,
    )
    is PdfAnnotation.InkStroke -> StoredPdfAnnotation(
        type = TYPE_INK,
        pageIndex = pageIndex,
        argb = argb,
        strokeWidthNorm = strokeWidthNorm,
        points = points.flatMap { listOf(it.first, it.second) },
    )
    is PdfAnnotation.TextNote -> StoredPdfAnnotation(
        type = TYPE_NOTE,
        pageIndex = pageIndex,
        nx = nx,
        ny = ny,
        text = text,
    )
}

fun StoredPdfAnnotation.toPdfAnnotation(): PdfAnnotation? = when (type) {
    TYPE_HIGHLIGHT -> PdfAnnotation.Highlight(
        pageIndex = pageIndex,
        rect = NormalizedRect(left, top, right, bottom),
        argb = argb,
    )
    TYPE_INK -> {
        val pairs = points.chunked(2).mapNotNull { chunk ->
            if (chunk.size == 2) chunk[0] to chunk[1] else null
        }
        PdfAnnotation.InkStroke(
            pageIndex = pageIndex,
            points = pairs,
            argb = argb,
            strokeWidthNorm = strokeWidthNorm,
        )
    }
    TYPE_NOTE -> PdfAnnotation.TextNote(
        pageIndex = pageIndex,
        nx = nx,
        ny = ny,
        text = text,
    )
    else -> null
}

fun computePdfId(docName: String, sourcePathOrUri: String?, pageCount: Int): String {
    val seed = when {
        !sourcePathOrUri.isNullOrBlank() -> "src:${sourcePathOrUri.trim()}|pages:$pageCount"
        else -> "name:${docName.trim()}|pages:$pageCount"
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
    return digest.take(PDF_ID_HASH_BYTES).joinToString("") { "%02x".format(it) }
}

/**
 * Atomic JSON sidecar persistence for PDF reading position, page bookmarks, and non-destructive annotations.
 */
class PdfStateStore(private val baseDir: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun fileFor(pdfId: String): File {
        val safeId = pdfId.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").ifBlank { "default" }
        if (!baseDir.exists()) baseDir.mkdirs()
        return File(baseDir, "$safeId.json")
    }

    @Synchronized
    fun load(pdfId: String, defaultTitle: String = ""): PdfReadingState {
        val file = fileFor(pdfId)
        if (!file.isFile) return PdfReadingState(pdfId = pdfId, title = defaultTitle)
        return runCatching {
            json.decodeFromString<PdfReadingState>(file.readText(Charsets.UTF_8))
        }.getOrElse { PdfReadingState(pdfId = pdfId, title = defaultTitle) }
    }

    @Synchronized
    fun save(state: PdfReadingState) {
        val file = fileFor(state.pdfId)
        val tmp = File(baseDir, "${file.name}.tmp")
        val payload = json.encodeToString(state.copy(updatedAtMs = System.currentTimeMillis()))
        tmp.writeText(payload, Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(payload, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
