package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.PdfPage

/**
 * Converts all pages of a document to one editable plain text block and back.
 *
 * Page breaks are visible marker lines such as `=== PAGE 2 ===`. This lets the
 * user edit the whole document in one text box instead of one line or one page
 * at a time. When the edited text has the same number of lines on a page, the
 * OCR boxes stay in place. When a page line count changes, that page gets
 * auto-placed boxes (see [LineLayout]) that the user can adjust in the preview.
 *
 * The section helpers at the bottom let AI fixes stream corrected text page by
 * page into the editor, so a stopped or failed call keeps everything that was
 * already corrected.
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
            // Same line count: every box, quad, and word anchor stays in place.
            return page.copy(
                lines = page.lines.mapIndexed { index, old ->
                    if (old.text == cleaned[index]) old else old.copy(text = cleaned[index])
                },
            )
        }
        if (cleaned.isEmpty()) {
            // Every line was removed (for example a page that held only a header).
            if (page.lines.isEmpty()) return page
            if (page.isRedactionMode) return page.copy(lines = emptyList())
            return page.copy(lines = emptyList(), layoutFallback = true)
        }
        if (page.isRedactionMode) {
            // Strict anchoring: never fall back to auto-placed or column boxes.
            val anchored = LineLayout.autoPlaced(
                oldLines = page.lines,
                texts = cleaned,
                pageIndex = page.index,
                idPrefix = "doc",
                isRedactionMode = true,
            )
            return page.copy(lines = anchored)
        }
        // Keep the old box of every line that still matches, so removed headers
        // do not pull the remaining text to the top of the page.
        val newLines = LineLayout.autoPlaced(page.lines, cleaned, page.index, "doc")
        return page.copy(
            lines = newLines,
            layoutFallback = true,
        )
    }

    /**
     * Adds [newLines] at the end of one page section, with one blank line before
     * them. Returns null when the section does not exist or the new lines are
     * blank. Page marker lines in the new text are made harmless.
     */
    fun appendToSection(text: String, sectionIndex: Int, newLines: List<String>): String? {
        val clean = newLines
            .flatMap { it.replace("\r\n", "\n").replace('\r', '\n').split("\n") }
            .map { line ->
                val trimmed = line.replace('\t', ' ').trimEnd()
                if (isPageMarker(trimmed)) trimmed.trim().trim('=').trim() else trimmed
            }
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
        if (clean.isEmpty()) return null
        val sections = parsePageSections(text)
        if (sectionIndex !in sections.indices) return null
        val target = sections[sectionIndex]
        val body = target.lines.toMutableList()
        while (body.isNotEmpty() && body.last().isBlank()) body.removeAt(body.lastIndex)
        if (body.isNotEmpty()) body += ""
        body += clean
        val updated = sections.toMutableList()
        updated[sectionIndex] = target.copy(lines = body)
        return joinPageSections(updated)
    }

    // ---------------------------------------------------------------------
    // Page sections and streaming AI edits
    // ---------------------------------------------------------------------

    /** One page section of the editor text. [marker] is the marker line, if the page has one. */
    data class PageSection(
        val marker: String?,
        val lines: List<String>,
    ) {
        fun body(): String = lines.joinToString("\n")

        fun render(): String = if (marker == null) body() else "$marker\n${body()}"
    }

    /** A contiguous group of page sections that fits one AI request. */
    data class SectionChunk(
        val startSection: Int,
        val endSection: Int,
        val text: String,
    )

    /** Splits text into page sections and keeps every marker line. Round-trips through [joinPageSections]. */
    fun parsePageSections(text: String): List<PageSection> {
        val normalized = normalizeNewlines(text)
        if (normalized.isEmpty()) return emptyList()
        val sections = ArrayList<PageSection>()
        var currentMarker: String? = null
        var currentLines = ArrayList<String>()
        var started = false
        for (line in normalized.split("\n")) {
            if (isPageMarker(line)) {
                if (started) {
                    sections += PageSection(currentMarker, currentLines)
                    currentLines = ArrayList()
                }
                currentMarker = line.trim()
                started = true
            } else {
                currentLines += line
                started = true
            }
        }
        if (started) sections += PageSection(currentMarker, currentLines)
        return sections
    }

    fun joinPageSections(sections: List<PageSection>): String =
        sections.joinToString("\n") { it.render() }

    /**
     * Groups whole page sections into AI requests. A chunk never exceeds
     * [maxChars] unless a single page section alone is larger than that.
     */
    fun sectionChunks(text: String, maxChars: Int): List<SectionChunk> {
        val sections = parsePageSections(text)
        if (sections.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(500)
        val chunks = ArrayList<SectionChunk>()
        var start = 0
        while (start < sections.size) {
            var end = start
            var size = 0
            while (end < sections.size) {
                val renderedLength = sections[end].render().length
                val extra = if (end == start) renderedLength else renderedLength + 1
                if (end > start && size + extra > limit) break
                size += extra
                end += 1
                if (size >= limit) break
            }
            val chunkText = sections.subList(start, end).joinToString("\n") { it.render() }
            chunks += SectionChunk(startSection = start, endSection = end, text = chunkText)
            start = end
        }
        return chunks
    }

    /** Splits one AI chunk into two halves on a page boundary, or null when it cannot be split. */
    fun splitChunkInHalf(chunk: SectionChunk): Pair<SectionChunk, SectionChunk>? {
        val count = chunk.endSection - chunk.startSection
        if (count < 2) return null
        val sections = parsePageSections(chunk.text)
        if (sections.size != count) return null
        val mid = count / 2
        val first = SectionChunk(
            startSection = chunk.startSection,
            endSection = chunk.startSection + mid,
            text = joinPageSections(sections.subList(0, mid)),
        )
        val second = SectionChunk(
            startSection = chunk.startSection + mid,
            endSection = chunk.endSection,
            text = joinPageSections(sections.subList(mid, count)),
        )
        if (first.text.isBlank() || second.text.isBlank()) return null
        return first to second
    }

    /**
     * Replaces the sections in [startSection, endSection) with [replacement].
     * Returns null when the reply changed the number of pages or the page
     * markers, so a bad reply can never corrupt the document structure.
     */
    fun replaceSections(
        text: String,
        startSection: Int,
        endSection: Int,
        replacement: String,
    ): String? {
        val doc = parsePageSections(text)
        if (startSection < 0 || endSection > doc.size || startSection >= endSection) return null
        val target = doc.subList(startSection, endSection)
        val incoming = parsePageSections(stripFences(replacement))
        if (incoming.size != target.size) return null
        for (index in target.indices) {
            if (!sameMarker(target[index].marker, incoming[index].marker)) return null
        }
        val updated = ArrayList<PageSection>(doc.size - target.size + incoming.size)
        updated += doc.subList(0, startSection)
        incoming.forEachIndexed { index, section ->
            updated += section.copy(marker = target[index].marker)
        }
        updated += doc.subList(endSection, doc.size)
        return joinPageSections(updated)
    }

    /**
     * Writes a partial streaming reply into the sections in [startSection, endSection).
     * Completed pages update as soon as their marker arrives; pages not yet in
     * the reply keep their current text. Returns null if the reply does not
     * match the chunk at all.
     */
    fun streamPartialSections(
        text: String,
        startSection: Int,
        endSection: Int,
        partialReply: String,
    ): String? {
        val doc = parsePageSections(text)
        if (startSection < 0 || endSection > doc.size || startSection >= endSection) return null
        val cleaned = stripFences(partialReply)
        if (cleaned.isEmpty()) return null
        val incoming = parsePageSections(cleaned)
        if (incoming.isEmpty()) return null
        val updated = doc.toMutableList()
        val limit = minOf(incoming.size, endSection - startSection)
        var changed = false
        for (index in 0 until limit) {
            val targetIndex = startSection + index
            val target = updated[targetIndex]
            val part = incoming[index]
            if (!sameMarker(target.marker, part.marker)) {
                if (index == 0) return null
                break
            }
            var newLines = part.lines
            val nextMarker = updated.getOrNull(targetIndex + 1)?.marker?.trim().orEmpty()
            if (nextMarker.isNotEmpty()) {
                // The reply may end in the middle of the next page marker. Keep
                // that half-typed marker line out of the finished page's text.
                while (newLines.isNotEmpty()) {
                    val last = newLines.last().trim()
                    val partialMarker = last.startsWith("=") && last.length < nextMarker.length && nextMarker.startsWith(last)
                    if (!partialMarker) break
                    newLines = newLines.dropLast(1)
                }
            }
            updated[targetIndex] = target.copy(lines = newLines)
            changed = true
        }
        if (!changed) return null
        return joinPageSections(updated)
    }

    private fun sameMarker(expected: String?, actual: String?): Boolean {
        if (expected == null || actual == null) return expected == null && actual == null
        return normalizeMarker(expected) == normalizeMarker(actual)
    }

    private fun normalizeMarker(line: String): String =
        line.trim().replace(Regex("\\s+"), " ").uppercase()

    private fun stripFences(content: String): String {
        var text = normalizeNewlines(content)
        if (text.startsWith("```")) {
            val firstNewline = text.indexOf('\n')
            text = if (firstNewline >= 0) text.substring(firstNewline + 1) else ""
        }
        val trimmedEnd = text.trimEnd()
        if (trimmedEnd.endsWith("```")) {
            text = trimmedEnd.dropLast(3)
        }
        return text
    }

    // ---------------------------------------------------------------------
    // Whole-text AI chunking
    // ---------------------------------------------------------------------

    /**
     * Splits text into line-aligned chunks for AI calls. No chunk is larger than
     * [maxChars] unless a single line is longer than that. A page marker is kept
     * with the page text that follows it when possible.
     */
    fun splitIntoAiChunks(text: String, maxChars: Int = 5000): List<String> {
        val normalized = normalizeNewlines(text)
        if (normalized.isEmpty()) return emptyList()
        if (normalized.length <= maxChars) return listOf(normalized)
        val chunks = ArrayList<String>()
        val current = ArrayList<String>()
        var currentLength = 0

        fun appendLine(line: String) {
            if (current.isNotEmpty()) currentLength += 1
            current += line
            currentLength += line.length
        }

        fun flush() {
            if (current.isEmpty()) return
            chunks += current.joinToString("\n")
            current.clear()
            currentLength = 0
        }

        for (line in normalized.split("\n")) {
            if (line.length > maxChars) {
                flush()
                var start = 0
                while (start < line.length) {
                    val end = minOf(start + maxChars, line.length)
                    chunks += line.substring(start, end)
                    start = end
                }
                continue
            }
            val extra = if (current.isEmpty()) line.length else line.length + 1
            if (currentLength + extra > maxChars) {
                val last = current.lastOrNull()
                val carry = if (current.size > 1 && last != null && isPageMarker(last) &&
                    last.length + 1 + line.length <= maxChars
                ) {
                    current.removeAt(current.lastIndex)
                } else {
                    null
                }
                flush()
                if (carry != null) appendLine(carry)
            }
            appendLine(line)
        }
        flush()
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

    /**
     * True when [after] keeps the page markers from [before] and did not drop
     * the text of a page. Some models keep marker lines but skip the page
     * content. Such a reply is incomplete and must be retried, never applied.
     */
    fun keepsPageText(before: String, after: String): Boolean {
        if (!keepsPageMarkers(before, after)) return false
        val beforeSections = parsePageSections(before)
        val afterSections = parsePageSections(after)
        if (beforeSections.size != afterSections.size) return false
        var beforeTotal = 0
        var afterTotal = 0
        for (index in beforeSections.indices) {
            val beforeChars = nonWhitespaceCount(beforeSections[index].lines)
            val afterChars = nonWhitespaceCount(afterSections[index].lines)
            beforeTotal += beforeChars
            afterTotal += afterChars
            if (beforeChars >= WIPED_PAGE_MIN_CHARS && afterChars == 0) return false
            if (beforeChars >= HEAVY_LOSS_PAGE_MIN_CHARS && afterChars * 10 < beforeChars) return false
        }
        if (beforeTotal >= TOTAL_LOSS_MIN_CHARS && afterTotal * 2 < beforeTotal) return false
        return true
    }

    private fun nonWhitespaceCount(lines: List<String>): Int =
        lines.sumOf { line -> line.count { !it.isWhitespace() } }

    private const val WIPED_PAGE_MIN_CHARS = 100
    private const val HEAVY_LOSS_PAGE_MIN_CHARS = 300
    private const val TOTAL_LOSS_MIN_CHARS = 400

    private fun markersOf(text: String): List<String> = normalizeNewlines(text)
        .split("\n")
        .map { it.trim() }
        .filter { isPageMarker(it) }
        .map { it.replace(Regex("\\s+"), " ").uppercase() }

    private fun normalizeNewlines(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')
}
