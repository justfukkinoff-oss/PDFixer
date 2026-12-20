package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import java.util.UUID

/**
 * Converts all pages of a document to one editable plain text block and back.
 *
 * Page breaks are visible marker lines such as `=== PAGE 2 ===`. This lets the
 * user edit the whole document in one text box instead of one line or one page
 * at a time. When the edited text has the same number of lines on a page, the
 * OCR boxes stay in place. When a page line count changes, that page falls back
 * to a clean single-column text layer for export.
 *
 * Pure Kotlin, so the codec is unit tested on the JVM.
 */
object DocumentTextCodec {

    private val PAGE_MARKER = Regex("^\\s*={2,}\\s*PAGE\\s+\\d+\\s*={2,}\\s*$", RegexOption.IGNORE_CASE)

    fun encode(pages: List<PdfPage>): String {
        if (pages.isEmpty()) return ""
        val out = StringBuilder()
        pages.forEachIndexed { position, page ->
            if (position > 0) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(marker(page.index)).append('\n')
            }
            out.append(page.lines.joinToString("\n") { it.text })
        }
        return out.toString()
    }

    fun marker(pageIndex: Int): String = "=== PAGE $pageIndex ==="

    fun isPageMarker(line: String): Boolean = PAGE_MARKER.matches(line)

    /** Splits edited text into page sections without the marker lines. */
    private fun splitSections(text: String): List<List<String>> {
        val normalized = normalizeNewlines(text)
        val sections = ArrayList<MutableList<String>>()
        sections += ArrayList<String>()
        for (line in normalized.split("\n")) {
            if (isPageMarker(line)) {
                sections += ArrayList<String>()
            } else {
                sections.last().add(line)
            }
        }
        return sections.map { it.toList() }
    }

    /**
     * Applies edited whole-document text to the existing pages.
     *
     * When marker lines match the page count, each section maps to its page.
     * Without markers the lines are distributed by the original page line
     * counts, so removing all markers still works for a full-document paste.
     */
    fun applyToPages(pages: List<PdfPage>, text: String): List<PdfPage> {
        if (pages.isEmpty()) return pages
        val sections = splitSections(text)
        val markerCount = sections.size - 1
        val mapped: List<List<String>> = when {
            markerCount > 0 && sections.size == pages.size -> sections
            markerCount == 0 -> distribute(pages, sections.single())
            else -> distribute(pages, sections.flatten())
        }
        return pages.mapIndexed { position, page ->
            applyLines(page, mapped[position])
        }
    }

    private fun distribute(pages: List<PdfPage>, lines: List<String>): List<List<String>> {
        val result = ArrayList<List<String>>(pages.size)
        var cursor = 0
        for ((position, page) in pages.withIndex()) {
            val original = page.lines.size
            val remaining = lines.size - cursor
            val take = if (position == pages.lastIndex) {
                maxOf(original, remaining).coerceAtLeast(0)
            } else {
                minOf(original, remaining.coerceAtLeast(0))
            }
            val end = minOf(lines.size, cursor + take)
            result += if (cursor >= lines.size) emptyList() else lines.subList(cursor, end)
            cursor = end
        }
        return result
    }

    private fun applyLines(page: PdfPage, lines: List<String>): PdfPage {
        val cleaned = lines.map { it.trimEnd() }
        if (cleaned.size == page.lines.size) {
            val changed = cleaned.zip(page.lines).any { (text, line) -> text != line.text }
            if (!changed) return page
            return page.copy(
                lines = page.lines.mapIndexed { index, old -> old.copy(text = cleaned[index]) },
            )
        }
        val tag = UUID.randomUUID().toString().take(6)
        val synthetic = NormalizedBox(0.05f, 0.05f, 0.95f, 0.08f)
        return page.copy(
            lines = cleaned.mapIndexed { index, text ->
                OcrLine(
                    id = "p${page.index}-doc-$tag-$index",
                    text = text,
                    box = synthetic,
                )
            },
            layoutFallback = true,
        )
    }

    /**
     * Splits text into line-aligned chunks for AI calls. No chunk is larger than
     * [maxChars] unless a single line is longer than that.
     */
    fun splitIntoAiChunks(text: String, maxChars: Int = 5000): List<String> {
        val normalized = normalizeNewlines(text)
        if (normalized.isEmpty()) return emptyList()
        if (normalized.length <= maxChars) return listOf(normalized)
        val chunks = ArrayList<String>()
        val current = StringBuilder()
        for (line in normalized.split("\n")) {
            if (line.length > maxChars) {
                if (current.isNotEmpty()) {
                    chunks += current.toString()
                    current.clear()
                }
                var start = 0
                while (start < line.length) {
                    val end = minOf(start + maxChars, line.length)
                    chunks += line.substring(start, end)
                    start = end
                }
                continue
            }
            val extra = if (current.isEmpty()) line.length else line.length + 1
            if (current.length + extra > maxChars) {
                chunks += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append('\n')
            current.append(line)
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    private fun normalizeNewlines(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')
}
