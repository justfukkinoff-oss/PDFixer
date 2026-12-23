package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrSegment
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import kotlin.math.max

/** One invisible text piece in PDF points, with a bottom-left origin. */
data class OverlayPiece(
    val text: String,
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float,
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
        c == '\u00A0' -> 278
        c == '\u2014' || c == '\u2026' -> 1000
        c == '\u2013' -> 556
        c == '\u2022' -> 350
        c == '\u2018' || c == '\u2019' || c == '\u201A' -> 222
        c == '\u201C' || c == '\u201D' || c == '\u201E' -> 333
        c == '\u2039' || c == '\u203A' -> 333
        c == '\u00AB' || c == '\u00BB' -> 556
        c == '\u00A9' || c == '\u00AE' -> 737
        c == '\u2122' -> 1000
        c == '\u00B0' -> 400
        c == '\u00B1' -> 584
        c == '\u00D7' -> 584
        c in "àáâãäå" -> 556
        c in "ÀÁÂÃÄÅ" -> 667
        c in "çèéêë" -> 500
        c in "ÇÈÉÊË" -> 722
        c in "ìíîï" -> 278
        c in "ÌÍÎÏ" -> 278
        c in "ñòóôõö" -> 556
        c in "ÑÒÓÔÕÖ" -> 722
        c in "ùúûü" -> 556
        c in "ÙÚÛÜ" -> 722
        c == 'ß' -> 611
        c == 'œ' -> 944
        c == 'Œ' -> 1000
        c == 'æ' -> 889
        c == 'Æ' -> 1000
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
 * Word/segment-aware layout:
 * - Emits one [OverlayPiece] per word when usable word boxes exist, preventing edits
 *   to one word from shifting other words on the same line.
 * - Otherwise emits one [OverlayPiece] per segment (preserving gutter gaps and
 *   separate stacked hyphenated-line heights).
 * - Computes fallback **per line/segment** rather than letting a sticky page-wide
 *   `layoutFallback` flag wipe out valid boxes on untouched lines.
 */
object OverlayLayout {

    data class PlanResult(
        val pieces: List<OverlayPiece>,
        val usedFallback: Boolean,
    )

    private const val FALLBACK_MARGIN = 0.05f

    fun plan(page: PdfPage): OverlayPlan {
        val width = page.widthPt.takeIf { it > 1f } ?: 612f
        val height = page.heightPt.takeIf { it > 1f } ?: 792f
        val nonBlankLines = page.lines.filter { it.text.isNotBlank() }
        if (nonBlankLines.isEmpty()) return OverlayPlan(emptyList(), false)

        val pieces = ArrayList<OverlayPiece>()
        var anyFallback = false
        var anyAnchored = false

        for (line in nonBlankLines) {
            val linePieces = planLine(line, width, height)
            if (linePieces != null && linePieces.isNotEmpty()) {
                pieces += linePieces
                anyAnchored = true
            } else {
                anyFallback = true
                // Per-line fallback: wrap only this line inside its horizontal bounds
                // or page margins without wiping out other valid lines on the page.
                val fallbackLinePieces = fallbackPiecesForLine(line, width, height)
                pieces += fallbackLinePieces
            }
        }

        if (!anyAnchored) {
            return OverlayPlan(flowLayout(page, width, height), true)
        }
        return OverlayPlan(pieces, anyFallback)
    }

    /**
     * Plans anchored pieces for a single line, preferring per-word boxes, then
     * per-segment boxes, then the line box itself. Returns null when this line
     * needs per-line fallback.
     */
    private fun planLine(line: OcrLine, widthPt: Float, heightPt: Float): List<OverlayPiece>? {
        val segments = line.safeSegments()
        if (segments.size > 1) {
            val out = ArrayList<OverlayPiece>()
            for (segment in segments) {
                val segPieces = planSegment(segment, widthPt, heightPt) ?: return null
                out += segPieces
            }
            if (out.isNotEmpty()) return out
        }

        val words = line.safeWords()
        if (words.isNotEmpty()) {
            val wordPieces = planWords(words, widthPt, heightPt)
            if (wordPieces != null && wordPieces.isNotEmpty()) return wordPieces
        }

        val text = sanitize(line.text)
        if (text.isEmpty()) return emptyList()
        if (!isBoxValidForText(line.text, line.box, widthPt, heightPt)) return null
        val rect = CoordinateMapper.normalizedBoxToPdfRect(line.box.clamped(), widthPt, heightPt)
        if (rect.width <= 0.5f || rect.height <= 0.5f) return null
        return listOf(OverlayPiece(text, rect.left, rect.bottom, rect.right, rect.top))
    }

    private fun planSegment(segment: OcrSegment, widthPt: Float, heightPt: Float): List<OverlayPiece>? {
        if (segment.text.isBlank()) return emptyList()
        val words = segment.safeWords()
        if (words.isNotEmpty()) {
            val wordPieces = planWords(words, widthPt, heightPt)
            if (wordPieces != null && wordPieces.isNotEmpty()) return wordPieces
        }
        val text = sanitize(segment.text)
        if (text.isEmpty()) return emptyList()
        if (!isBoxValidForText(segment.text, segment.box, widthPt, heightPt)) return null
        val rect = CoordinateMapper.normalizedBoxToPdfRect(segment.box.clamped(), widthPt, heightPt)
        if (rect.width <= 0.5f || rect.height <= 0.5f) return null
        return listOf(OverlayPiece(text, rect.left, rect.bottom, rect.right, rect.top))
    }

    private fun planWords(words: List<OcrWord>, widthPt: Float, heightPt: Float): List<OverlayPiece>? {
        val nonBlank = words.filter { it.text.isNotBlank() }
        if (nonBlank.isEmpty()) return emptyList()
        val out = ArrayList<OverlayPiece>(nonBlank.size)
        for (word in nonBlank) {
            val text = sanitize(word.text)
            if (text.isEmpty()) continue
            if (!word.box.isUsable()) return null
            if (word.box.height > 0.35f) return null
            val rect = CoordinateMapper.normalizedBoxToPdfRect(word.box.clamped(), widthPt, heightPt)
            if (rect.width <= 0.5f || rect.height <= 0.5f) return null
            val fontSize = rect.height * 0.82f
            if (fontSize < 1.5f) return null
            out += OverlayPiece(text, rect.left, rect.bottom, rect.right, rect.top)
        }
        return out
    }

    private fun isBoxValidForText(rawText: String, box: NormalizedBox, widthPt: Float, heightPt: Float): Boolean {
        if (!box.isUsable()) return false
        if (rawText.contains('\n') || rawText.contains('\r') || rawText.contains('\t')) return false
        if (box.height > 0.35f) return false
        val boxWidthPt = box.width * widthPt
        val boxHeightPt = box.height * heightPt
        val fontSize = boxHeightPt * 0.82f
        if (fontSize < 1.5f) return false
        val naturalWidth = PdfFontMetrics.measure(rawText.trim(), fontSize)
        if (naturalWidth > boxWidthPt * 2.4f) return false
        return true
    }

    private fun fallbackPiecesForLine(line: OcrLine, width: Float, height: Float): List<OverlayPiece> {
        val subLines = line.text.replace("\r\n", "\n").replace('\r', '\n').split("\n")
            .map { sanitize(it) }
            .filter { it.isNotEmpty() }
        if (subLines.isEmpty()) return emptyList()

        val marginX = width * FALLBACK_MARGIN
        val usableWidth = max(20f, width - marginX * 2f)
        val anchorBox = if (line.box.isUsable()) line.box.clamped() else NormalizedBox(0.05f, 0.05f, 0.95f, 0.08f)
        val rect = CoordinateMapper.normalizedBoxToPdfRect(anchorBox, width, height)
        val fontSize = (rect.height * 0.78f).coerceIn(7f, 16f)
        val rows = subLines.flatMap { PdfFontMetrics.wrapText(it, fontSize, usableWidth) }
        val advance = fontSize * 1.25f
        val textHeight = fontSize * 1.05f
        val out = ArrayList<OverlayPiece>(rows.size)
        var top = rect.top.coerceIn(textHeight, height)
        for (row in rows) {
            if (top - textHeight < 0f) break
            out += OverlayPiece(
                text = row,
                left = marginX,
                right = marginX + usableWidth,
                top = top,
                bottom = top - textHeight,
            )
            top -= advance
        }
        return out
    }

    /** True when the page has no usable anchored boxes and requires full-page flow layout. */
    fun needsFallback(page: PdfPage, widthPt: Float = page.widthPt, heightPt: Float = page.heightPt): Boolean {
        val nonBlank = page.lines.filter { it.text.isNotBlank() }
        if (nonBlank.isEmpty()) return false
        val width = widthPt.takeIf { it > 1f } ?: 612f
        val height = heightPt.takeIf { it > 1f } ?: 792f
        return nonBlank.none { planLine(it, width, height) != null }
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
