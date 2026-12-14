package app.mbrowser.engine

import app.mbrowser.engine.documents.R

/**
 * Extracts readable page-by-page sections from a [PdfTextSession] into a synthetic [LocalDocument]
 * so [app.mbrowser.engine.book.BookNarrationController] can narrate PDFs using cloud or offline Piper voices.
 */
object PdfNarrationAdapter {
    private val paragraphBreakRegex = Regex("""\s*\n\s*""")

    suspend fun buildNarrationDocument(
        title: String,
        source: LocalDocumentSource,
        textSession: PdfTextSession,
    ): LocalDocument {
        val totalPages = textSession.pageCount
        val sections = mutableListOf<DocumentSection>()
        var charOffset = 0
        for (idx in 0 until totalPages) {
            val layer = textSession.extractPage(idx)
            val paragraphs = splitPageParagraphs(layer.plainText)
            if (paragraphs.isNotEmpty()) {
                val joined = paragraphs.joinToString("\n\n")
                sections.add(
                    DocumentSection(
                        title = docStr(R.string.doc_page_num, "Page %1\$d", idx + 1),
                        level = 0,
                        text = joined,
                        charOffsetStart = charOffset,
                        charCount = joined.length,
                        paragraphs = paragraphs.map { paragraphText ->
                            BookParagraph(
                                text = paragraphText,
                                kind = BookParagraphKind.NORMAL,
                            )
                        },
                    ),
                )
                charOffset += joined.length
            }
        }
        val cleanTitle = title.ifBlank { source.name.substringBeforeLast('.') }
            .ifBlank { docStr(R.string.doc_pdf_doc_title, "PDF document") }
        return LocalDocument(
            sections = sections,
            format = DocumentFormat.BOOK,
            bookMeta = BookMetadata(
                title = cleanTitle,
                totalChars = charOffset,
            ),
        )
    }

    private fun splitPageParagraphs(rawText: String): List<String> {
        val clean = rawText.replace("\r\n", "\n").trim()
        if (clean.isEmpty()) return emptyList()
        return clean.split(paragraphBreakRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }
}
