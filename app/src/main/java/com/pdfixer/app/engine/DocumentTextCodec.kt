package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.PdfPage

/**
 * Converts all pages of a document to one editable plain text block and back.
 *
 * Page breaks are visible marker lines such as `=== PAGE 2 ===`. When edited text
 * is applied back, each page uses LCS sequence alignment via [CleanupEngine.remapLines]
 * so untouched lines keep their exact original IDs and bounding boxes even when lines
 * are inserted, deleted, or merged.
 *
 * When some page markers are present but do not match the total page count, sections
 * are matched explicitly by parsed page number rather than greedily flattening and
 * shifting lines across pages.
 *
 * Pure Kotlin, so the codec is unit tested on the JVM.
 */
object DocumentTextCodec {

    private val PAGE_MARKER = Regex("^\\s*={2,}\\s*PAGE\\s+(\\d+)\\s*={2,}\\s*$", RegexOption.IGNORE_CASE)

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

    private fun parseMarkerPageIndex(line: String): Int? =
        PAGE_MARKER.matchEntire(line)?.groupValues?.getOrNull(1)?.toIntOrNull()

    /** Splits edited text into page sections along with each section's optional marker page index. */
    private fun splitKeyedSections(text: String, firstPageIndex: Int): List<Pair<Int?, List<String>>> {
        val normalized = normalizeNewlines(text)
        val sections = ArrayList<Pair<Int?, MutableList<String>>>()
        sections += firstPageIndex to ArrayList<String>()
        for (line in normalized.split("\n")) {
            val markerPage = parseMarkerPageIndex(line)
            if (markerPage != null) {
                sections += markerPage to ArrayList<String>()
            } else {
                sections.last().second.add(line)
            }
        }
        return sections.map { it.first to it.second.toList() }
    }

    /**
     * Applies edited whole-document text to the existing pages.
     *
     * - When marker count matches the page count, each section maps 1:1 to its page.
     * - When all markers were removed, lines are distributed by original page line counts.
     * - When markers are partially missing or edited, sections are matched by explicit
     *   page number so missing/extra markers never cascade line drift across pages.
     */
    fun applyToPages(pages: List<PdfPage>, text: String): List<PdfPage> {
        if (pages.isEmpty()) return pages
        val keyedSections = splitKeyedSections(text, pages.first().index)
        val markerCount = keyedSections.size - 1
        val mapped: List<List<String>> = when {
            markerCount > 0 && keyedSections.size == pages.size -> keyedSections.map { it.second }
            markerCount == 0 -> distribute(pages, keyedSections.single().second)
            else -> {
                // Avoid greedy cross-page slicing when markers mismatch: match by page index
                // and leave any unmatched page untouched.
                val byPage = LinkedHashMap<Int, List<String>>()
                for ((pageIndex, sectionLines) in keyedSections) {
                    if (pageIndex != null && !byPage.containsKey(pageIndex)) {
                        byPage[pageIndex] = sectionLines
                    }
                }
                pages.map { page -> byPage[page.index] ?: page.lines.map { it.text } }
            }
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
                lines = page.lines.mapIndexed { index, old ->
                    if (cleaned[index] == old.text) old else CleanupEngine.updateLinePreservingGeometry(old, cleaned[index])
                },
            )
        }
        val (remapped, needsFallback) = CleanupEngine.remapLines(
            pageIndex = page.index,
            oldLines = page.lines,
            newText = cleaned.joinToString("\n"),
            alreadyFallback = page.layoutFallback,
        )
        return page.copy(
            lines = remapped,
            layoutFallback = needsFallback,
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
