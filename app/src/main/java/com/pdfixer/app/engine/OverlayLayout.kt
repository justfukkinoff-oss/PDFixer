package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PdfPoint
import com.pdfixer.app.domain.model.PdfQuad
import kotlin.math.max
import kotlin.math.min

/** One invisible text piece in PDF points, with a bottom-left origin. */
data class OverlayPiece(
    val text: String,
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float,
    /** Adds a real space glyph after this piece so text tools read spaces between words. */
    val trailingSpace: Boolean = false,
    /** Rotated scan anchor in PDF points. Null uses the axis-aligned box. */
    val quad: PdfQuad? = null,
)

data class OverlayPlan(
    val pieces: List<OverlayPiece>,
    val usedFallback: Boolean,
)

/** Helvetica width estimates (AFM units / 1000) for layout and PDF text matrices. */
object PdfFontMetrics {
    private val asciiWidths = intArrayOf(
        278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556,
        1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556,
        333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
        556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584,
    )

    /** Width in text-space units for one character. Used only for metrics, not drawing. */
    fun charWidthUnits(c: Char): Int = when {
        c.code in 32..126 -> asciiWidths[c.code - 32]
        c == '\u2014' || c == '\u2026' -> 1000
        c == '\u2018' || c == '\u2019' || c == '\u201C' || c == '\u201D' -> 333
        c.code > 126 -> 556
        else -> 278
    }

    fun measure(text: String, fontSize: Float): Float {
        var units = 0L
        for (c in text) units += charWidthUnits(c)
        return units / 1000f * fontSize
    }

    /** Greedy word wrap that never drops characters. */
    fun wrapText(text: String, fontSize: Float, maxWidth: Float): List<String> {
        if (text.isEmpty()) return emptyList()
        if (maxWidth <= 1f || measure(text, fontSize) <= maxWidth) return listOf(text)
        val rows = ArrayList<String>()
        val current = StringBuilder()
        for (word in text.split(Regex("\\s+"))) {
            if (word.isEmpty()) continue
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (current.isNotEmpty() && measure(candidate, fontSize) > maxWidth) {
                rows += current.toString()
                current.clear()
                // Break a single word that is wider than the column.
                if (measure(word, fontSize) > maxWidth) {
                    var chunk = StringBuilder()
                    for (ch in word) {
                        if (chunk.isNotEmpty() && measure(chunk.toString() + ch, fontSize) > maxWidth) {
                            rows += chunk.toString()
                            chunk = StringBuilder()
                        }
                        chunk.append(ch)
                    }
                    current.append(chunk)
                } else {
                    current.append(word)
                }
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(word)
            }
        }
        if (current.isNotEmpty()) rows += current.toString()
        return rows
    }
}

/**
 * Turns cleaned lines into invisible text positions.
 *
 * Normal case: each piece uses the original OCR line box.
 * Fallback case: when boxes are missing, invalid, or text was heavily merged or
 * split, text is wrapped into one clean column inside page margins. The visual
 * page image is never changed.
 */
object OverlayLayout {

    data class PlanResult(
        val pieces: List<OverlayPiece>,
        val usedFallback: Boolean,
    )

    private const val FALLBACK_MARGIN = 0.05f
    private val WHITESPACE = Regex("\\s+")

    fun plan(page: PdfPage): OverlayPlan {
        val width = page.widthPt.takeIf { it > 1f } ?: 612f
        val height = page.heightPt.takeIf { it > 1f } ?: 792f
        if (page.lines.none { it.text.isNotBlank() }) return OverlayPlan(emptyList(), page.layoutFallback)

        // Redaction mode: every line stays on its original anchor. There is no
        // column reflow and no auto-placed box. Edited text is fitted inside the
        // original box by scaling the PDF text matrix horizontally.
        if (page.isRedactionMode) {
            return OverlayPlan(strictPieces(page, width, height), false)
        }

        if (!needsFallback(page, width, height)) {
            val pieces = ArrayList<OverlayPiece>()
            var allLinesValid = true
            for (line in page.lines) {
                val text = sanitize(line.text)
                if (text.isEmpty()) continue
                // Word boxes keep search hits and highlights on the real words,
                // even when the line box also covers a line number and its gap.
                val words = wordPieces(line, width, height)
                if (words != null) {
                    pieces += words
                } else {
                    val piece = linePiece(text, line, width, height)
                    if (piece == null) {
                        allLinesValid = false
                        break
                    }
                    pieces += piece
                }
            }
            if (allLinesValid && pieces.isNotEmpty()) {
                return OverlayPlan(pieces, false)
            }
        }
        return OverlayPlan(flowLayout(page, width, height), true)
    }

    /** Strict anchors for redaction mode: words when the word count matches, else the line. */
    private fun strictPieces(page: PdfPage, width: Float, height: Float): List<OverlayPiece> {
        val pieces = ArrayList<OverlayPiece>()
        for (line in page.lines) {
            val text = sanitize(line.text)
            if (text.isEmpty()) continue
            val words = wordPieces(line, width, height)
            if (words != null) {
                pieces += words
            } else {
                linePiece(text, line, width, height)?.let { pieces += it }
            }
        }
        return pieces
    }

    /** One piece for a whole line: rotated OCR corners when present, else the line box. */
    private fun linePiece(text: String, line: OcrLine, width: Float, height: Float): OverlayPiece? {
        val quad = line.quad
        if (quad != null && quad.isUsable()) {
            val pdfQuad = CoordinateMapper.normalizedQuadToPdf(quad, width, height)
            val rect = pdfQuad.bounds()
            if (rect.width <= 0.5f || rect.height <= 0.5f) return null
            return OverlayPiece(
                text = text,
                left = rect.left,
                bottom = rect.bottom,
                right = rect.right,
                top = rect.top,
                quad = pdfQuad,
            )
        }
        val clamped = line.box.clamped()
        val rect = CoordinateMapper.normalizedBoxToPdfRect(clamped, width, height)
        if (rect.width <= 0.5f || rect.height <= 0.5f) return null
        return OverlayPiece(
            text = text,
            left = rect.left,
            bottom = rect.bottom,
            right = rect.right,
            top = rect.top,
            quad = axisQuad(rect.left, rect.bottom, rect.right, rect.top),
        )
    }

    /** Axis-aligned quad for boxes without OCR corners, so every anchor uses the full Tm path. */
    private fun axisQuad(left: Float, bottom: Float, right: Float, top: Float): PdfQuad = PdfQuad(
        topLeft = PdfPoint(left, top),
        topRight = PdfPoint(right, top),
        bottomRight = PdfPoint(right, bottom),
        bottomLeft = PdfPoint(left, bottom),
    )

    /**
     * One invisible piece per OCR word, placed at its own box. Returns null
     * when the line has no usable word boxes or the word count no longer
     * matches the edited line text, so the caller can use the line box.
     */
    private fun wordPieces(line: OcrLine, width: Float, height: Float): List<OverlayPiece>? {
        val tokens = line.text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val wordTokens = ArrayList<Pair<String, OcrWord>>()
        for (word in line.words.orEmpty()) {
            if (!word.hasCorners && !word.box.isUsable()) return null
            for (part in word.text.trim().split(WHITESPACE)) {
                if (part.isNotEmpty()) wordTokens += part to word
            }
        }
        if (wordTokens.size != tokens.size) return null
        val pieces = ArrayList<OverlayPiece>(tokens.size)
        for (index in tokens.indices) {
            val text = sanitize(tokens[index])
            if (text.isEmpty()) return null
            val word = wordTokens[index].second
            val rotated = word.quad
            if (rotated != null) {
                val pdfQuad = CoordinateMapper.normalizedQuadToPdf(rotated, width, height)
                val rect = pdfQuad.bounds()
                if (rect.width <= 0.5f || rect.height <= 0.5f) return null
                pieces += OverlayPiece(
                    text = text,
                    left = rect.left,
                    bottom = rect.bottom,
                    right = rect.right,
                    top = rect.top,
                    trailingSpace = index < tokens.lastIndex,
                    quad = pdfQuad,
                )
            } else {
                val rect = CoordinateMapper.normalizedBoxToPdfRect(word.box.clamped(), width, height)
                if (rect.width <= 0.5f || rect.height <= 0.5f) return null
                pieces += OverlayPiece(
                    text = text,
                    left = rect.left,
                    bottom = rect.bottom,
                    right = rect.right,
                    top = rect.top,
                    trailingSpace = index < tokens.lastIndex,
                    quad = axisQuad(rect.left, rect.bottom, rect.right, rect.top),
                )
            }
        }
        return pieces
    }

    /**
     * True when the line boxes cannot hold the current text at all (missing
     * boxes, invalid sizes, or extremely squeezed text). Auto-placed boxes from
     * [LineLayout] are real boxes and are used as they are, so the user can
     * adjust them in the preview.
     */
    fun needsFallback(page: PdfPage, widthPt: Float = page.widthPt, heightPt: Float = page.heightPt): Boolean {
        // Redaction mode uses strict anchors and never reflows a column.
        if (page.isRedactionMode) return false
        val nonBlank = page.lines.filter { it.text.isNotBlank() }
        if (nonBlank.isEmpty()) return false
        if (nonBlank.any { !it.box.isUsable() || it.text.contains('\n') || it.text.contains('\r') || it.text.contains('\t') }) {
            return true
        }
        for (line in nonBlank) {
            val box = line.box
            // A box that covers most of the page height is almost always merged lines.
            if (box.height > 0.35f) return true
            val boxWidthPt = box.width * widthPt
            val boxHeightPt = box.height * heightPt
            val fontSize = boxHeightPt * 0.82f
            if (fontSize < 1.5f) return true
            val naturalWidth = PdfFontMetrics.measure(line.text.trim(), fontSize)
            // Extremely squeezed text means lines were merged without new boxes.
            if (naturalWidth > boxWidthPt * 2.4f) return true
        }
        return false
    }

    private fun flowLayout(page: PdfPage, width: Float, height: Float): List<OverlayPiece> {
        val logicalLines = page.lines
            .flatMap { it.text.replace("\r\n", "\n").replace('\r', '\n').split("\n") }
            .map { sanitize(it) }
            .filter { it.isNotEmpty() }
        if (logicalLines.isEmpty()) return emptyList()

        val marginX = width * FALLBACK_MARGIN
        val marginY = height * FALLBACK_MARGIN
        val usableWidth = max(20f, width - marginX * 2f)
        val usableHeight = max(20f, height - marginY * 2f)

        val validHeights = page.lines.filter { it.box.isUsable() }.map { it.box.height * height }
        val medianHeight = validHeights.sorted().let { if (it.isEmpty()) height * 0.018f else it[it.size / 2] }
        var fontSize = (medianHeight * 0.78f).coerceIn(7f, 18f)
        if (fontSize <= 0f) fontSize = 11f
        val minimumFont = 3.2f

        var rows: List<String>
        while (true) {
            rows = logicalLines.flatMap { PdfFontMetrics.wrapText(it, fontSize, usableWidth) }
            val advance = fontSize * 1.32f
            if (rows.size * advance <= usableHeight || fontSize <= minimumFont) break
            fontSize = max(minimumFont, fontSize * 0.9f)
        }

        val advance = fontSize * 1.32f
        val textHeight = fontSize * 1.08f
        val pieces = ArrayList<OverlayPiece>(rows.size)
        var baselineTop = height - marginY
        for (row in rows) {
            if (baselineTop - textHeight < 0f) break
            pieces += OverlayPiece(
                text = row,
                left = marginX,
                right = marginX + usableWidth,
                top = baselineTop,
                bottom = baselineTop - textHeight,
            )
            baselineTop -= advance
        }
        return pieces
    }

    private fun sanitize(text: String): String = text
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace('\t', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
}
