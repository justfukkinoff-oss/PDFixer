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

    /**
     * Splits an AI request chunk in two at a line boundary when the provider
     * reports that the text was too long or the reply was cut off. The split
     * prefers to start the second part on a page marker so pages stay whole.
     * Returns null when the text is already too small to split usefully.
     */
    fun splitForRetry(text: String, minChars: Int = 2000): Pair<String, String>? {
        val normalized = normalizeNewlines(text)
        if (normalized.length < minChars * 2) return null
        val lines = normalized.split("\n")
        if (lines.size < 2) {
            val middle = normalized.length / 2
            val first = normalized.substring(0, middle)
            val second = normalized.substring(middle)
            return if (first.isBlank() || second.isBlank()) null else first to second
        }
        val target = normalized.length / 2
        var bestMarkerIndex = -1
        var bestMarkerDistance = Int.MAX_VALUE
        var offset = 0
        for ((position, line) in lines.withIndex()) {
            if (position > 0 && isPageMarker(line)) {
                val distance = kotlin.math.abs(offset - target)
                if (distance < bestMarkerDistance) {
                    bestMarkerDistance = distance
                    bestMarkerIndex = position
                }
            }
            offset += line.length + 1
        }
        val splitIndex = if (bestMarkerIndex > 0) {
            bestMarkerIndex
        } else {
            var running = 0
            var index = 1
            for (position in 0 until lines.size - 1) {
                running += lines[position].length + 1
                index = position + 1
                if (running >= target) break
            }
            index
        }
        val first = lines.subList(0, splitIndex).joinToString("\n")
        val second = lines.subList(splitIndex, lines.size).joinToString("\n")
        if (first.isBlank() || second.isBlank()) return null
        return first to second
    }

    /**
     * True when [after] still has the same page marker lines, in the same order,
     * as [before]. Whole-document AI fixes must never add, drop, or reorder pages.
     */
    fun keepsPageMarkers(before: String, after: String): Boolean {
        val expected = markersOf(before)
        val actual = markersOf(after)
        return expected == actual
    }

    private fun markersOf(text: String): List<String> = normalizeNewlines(text)
        .split("\n")
        .map { it.trim() }
        .filter { isPageMarker(it) }
        .map { it.replace(Regex("\\s+"), " ").uppercase() }

    private fun normalizeNewlines(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')
}
