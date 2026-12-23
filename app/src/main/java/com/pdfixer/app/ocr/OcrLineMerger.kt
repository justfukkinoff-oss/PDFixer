package com.pdfixer.app.ocr

import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrSegment
import kotlin.math.abs
import kotlin.math.max

/**
 * Turns raw OCR fragments into visual text lines.
 *
 * ML Kit can return the left column of line numbers as its own block. The raw
 * list then holds all numbers first and the body text later. This merger joins
 * every fragment that sits on the same visual row, so a line number and its
 * text stay on one line while preserving child [OcrSegment] and word boxes
 * across gutter gaps. Rows are ordered from top to bottom and fragments in a
 * row are joined from left to right.
 *
 * Pure Kotlin, so the row logic is unit tested on the JVM.
 */
object OcrLineMerger {

    /** A short token that looks like a transcript or page line number. */
    private val LINE_NUMBER = Regex("^\\d{1,4}[.)]?$")

    /** Normal horizontal gap between two fragments that belong to one line. */
    private const val SMALL_GAP = 0.06f

    /** Slightly wider gap that still reads as one line when neither part is a number. */
    private const val MEDIUM_GAP = 0.12f

    fun merge(raw: List<OcrLine>, pageIndex: Int = 0): List<OcrLine> {
        val fragments = raw.filter { it.text.isNotBlank() }
        if (fragments.size <= 1) return relabel(fragments, pageIndex)

        data class Row(
            val items: MutableList<OcrLine>,
            /** Immutable initial centerY preserving sorted row order for early-exit scans. */
            val anchorCenterY: Float,
            var centerY: Float,
            var height: Float,
        )

        val rows = ArrayList<Row>()
        val sorted = fragments.sortedWith(
            compareBy(
                { (it.box.top + it.box.bottom) / 2f },
                { it.box.left },
            ),
        )
        for (fragment in sorted) {
            val centerY = (fragment.box.top + fragment.box.bottom) / 2f
            val height = max(fragment.box.height, 0.001f)
            var match: Row? = null
            for (row in rows.asReversed()) {
                val tolerance = 0.6f * max(row.height, height)
                if (abs(centerY - row.centerY) <= tolerance) {
                    match = row
                    break
                }
                // Early exit uses the immutable anchorCenterY so running-average
                // updates to row.centerY cannot break sorted order assumptions.
                if (row.anchorCenterY < centerY - tolerance * 2f) break
            }
            if (match == null) {
                rows += Row(mutableListOf(fragment), centerY, centerY, height)
            } else {
                val count = match.items.size
                match.centerY = (match.centerY * count + centerY) / (count + 1)
                match.height = max(match.height, height)
                match.items += fragment
            }
        }

        val merged = ArrayList<OcrLine>(rows.size)
        for (row in rows) {
            val ordered = row.items.sortedBy { it.box.left }
            var current = ensureSegments(ordered.first())
            for (rawNext in ordered.drop(1)) {
                val next = ensureSegments(rawNext)
                val gap = next.box.left - current.box.right
                val leftIsNumber = LINE_NUMBER.matches(current.text.trim())
                val rightIsNumber = LINE_NUMBER.matches(next.text.trim())
                val shouldJoin = gap <= SMALL_GAP ||
                    (leftIsNumber && !rightIsNumber) ||
                    (!leftIsNumber && !rightIsNumber && gap <= MEDIUM_GAP)
                if (shouldJoin) {
                    current = current.copy(
                        text = (current.text.trimEnd() + " " + next.text.trimStart()).trim(),
                        box = current.box.union(next.box),
                        words = current.safeWords() + next.safeWords(),
                        segments = current.safeSegments() + next.safeSegments(),
                    )
                } else {
                    merged += current
                    current = next
                }
            }
            merged += current
        }
        return relabel(
            merged.sortedWith(compareBy({ it.box.top }, { it.box.left })),
            pageIndex,
        )
    }

    private fun ensureSegments(line: OcrLine): OcrLine {
        val existingSegments = line.safeSegments()
        if (existingSegments.isNotEmpty()) return line
        val segment = OcrSegment(
            id = "${line.id}-s0",
            text = line.text,
            box = line.box,
            words = line.safeWords(),
        )
        return line.copy(segments = listOf(segment))
    }

    private fun relabel(lines: List<OcrLine>, pageIndex: Int): List<OcrLine> =
        lines.mapIndexed { index, line ->
            val ensured = ensureSegments(line)
            OcrLine(
                id = "p$pageIndex-m$index",
                text = ensured.text,
                box = ensured.box,
                words = ensured.safeWords(),
                segments = ensured.safeSegments(),
                isHeaderFooter = ensured.isHeaderFooter,
            )
        }
}
