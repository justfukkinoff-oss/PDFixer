package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import java.util.UUID

/**
 * Adds an AI-written description to a page as editable text lines. The page
 * image never changes. Export turns these lines into the invisible searchable
 * text layer, so text-only AI models and search tools can use the description.
 */
object PhotoDescriptions {
    const val DEFAULT_PROMPT =
        "Describe this page image in detail for a reader who cannot see it. " +
            "Include the main subjects, people, setting, objects, actions, layout, diagrams, and visible text. " +
            "Be specific and factual. Do not guess identities or add facts that are not visible."

    /** Pages with at most this many non-whitespace OCR characters are picked by default. */
    const val LOW_TEXT_MAX_CHARS = 100

    fun looksLikePhotoPage(page: PdfPage): Boolean {
        val chars = page.lines.sumOf { line -> line.text.count { !it.isWhitespace() } }
        return chars <= LOW_TEXT_MAX_CHARS
    }

    /**
     * Appends [description] below any existing text on [page] as editable text
     * lines. Every line gets its own box, like OCR lines, so the preview shows
     * real shaded boxes that can be adjusted. Returns the same page when the
     * description is blank.
     */
    fun apply(page: PdfPage, description: String): PdfPage {
        val lines = description
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split("\n")
            .map { it.trimEnd() }
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
        if (lines.isEmpty()) return page

        val placed = LineLayout.autoPlaced(
            oldLines = page.lines,
            texts = page.lines.map { it.text } + lines,
            pageIndex = page.index,
            idPrefix = "desc",
            isRedactionMode = page.isRedactionMode,
        )
        return page.copy(
            lines = placed,
            layoutFallback = if (page.isRedactionMode) page.layoutFallback else true,
        )
    }
}
