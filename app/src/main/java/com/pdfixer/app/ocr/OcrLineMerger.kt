package com.pdfixer.app.ocr

import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import kotlin.math.abs
import kotlin.math.max

/**
 * Turns raw OCR fragments into visual text lines.
 *
 * ML Kit can return the left column of line numbers as its own block. The raw
 * list then holds all numbers first and the body text later. This merger joins
 * every fragment that sits on the same visual row, so a line number and its
 * text stay on one line. Rows are ordered from top to bottom and fragments in a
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

    /**
     * Joins raw OCR fragments into visual rows. When [isRedactionMode] is true
     * the merge is skipped, so every fragment keeps its exact coordinates and
     * reading order.
     */
    fun merge(raw: List<OcrLine>, pageIndex: Int = 0, isRedactionMode: Boolean = false): List<OcrLine> {
        val fragments = raw.filter { it.text.isNotBlank() }
        if (isRedactionMode || fragments.size <= 1) return relabel(fragments, pageIndex)

        data class Row(val items: MutableList<OcrLine>, var centerY: Float, var height: Float)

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
                // Rows are ordered by center, so far rows cannot match.
                if (row.centerY < centerY - tolerance) break
            }
            if (match == null) {
                rows += Row(mutableListOf(fragment), centerY, height)
            } else {
                val count = match.items.size
                match.centerY = (match.centerY * count + centerY) / (count + 1)
                match.height = (match.height * count + height) / (count + 1)
                match.items += fragment
            }
        }

        val merged = ArrayList<OcrLine>(rows.size)
        for (row in rows) {
            val ordered = row.items.sortedBy { it.box.left }
            var current = ordered.first()
            for (next in ordered.drop(1)) {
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
                        words = current.words.orEmpty() + next.words.orEmpty(),
                        cornerPoints = mergeRowCorners(current, next),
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

    private fun relabel(lines: List<OcrLine>, pageIndex: Int): List<OcrLine> =
        lines.mapIndexed { index, line ->
            OcrLine(
                id = "p$pageIndex-m$index",
                text = line.text,
                box = line.box,
                words = line.words.orEmpty(),
                cornerPoints = line.cornerPoints,
            )
        }

    /**
     * Corners of a joined row. Both parts must have OCR corners with almost the
     * same tilt. The outer corners of the two parts form the merged quad.
     */
    private fun mergeRowCorners(left: OcrLine, right: OcrLine): List<NormalizedPoint> {
        val a = left.quad ?: return emptyList()
        val b = right.quad ?: return emptyList()
        val leftIsFirst = left.box.left <= right.box.left
        val first = if (leftIsFirst) a else b
        val second = if (leftIsFirst) b else a
        if (abs(first.rotationRadians - second.rotationRadians) > MAX_ROW_ANGLE_DIFF) return emptyList()
        val merged = NormalizedQuad(
            topLeft = first.topLeft,
            topRight = second.topRight,
            bottomRight = second.bottomRight,
            bottomLeft = first.bottomLeft,
        )
        return if (merged.isUsable()) merged.points() else emptyList()
    }

    private const val MAX_ROW_ANGLE_DIFF = 0.09f // about 5 degrees
}
