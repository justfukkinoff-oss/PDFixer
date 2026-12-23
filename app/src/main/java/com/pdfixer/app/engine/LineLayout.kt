package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.normalizedQuadFromPoints
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Box helpers and pure box drag math.
 *
 * Text edits never use line matching or column placement: [AnchorAligner]
 * keeps every word on its OCR anchor. [spread] is used only for a page with no
 * OCR geometry at all, and [repairPiledBoxes] fixes old drafts. [BoxEditor] is
 * the math for moving or resizing a box by hand in the preview.
 */
object LineLayout {

    /** Common left and right edge of the page text column, in page-normalized units. */
    fun textColumn(oldLines: List<OcrLine>): Pair<Float, Float> {
        val usable = oldLines.map { it.box }.filter { it.isUsable() }
        if (usable.isEmpty()) return 0.05f to 0.95f
        val left = usable.minOf { it.left }.coerceIn(0f, 0.35f)
        val right = usable.maxOf { it.right }.coerceIn(0.65f, 1f)
        return left to max(right, min(1f, left + 0.4f))
    }

    private data class Band(
        val left: Float,
        val right: Float,
        val top: Float,
        val bottom: Float,
        val medianHeight: Float,
        val usable: List<NormalizedBox>,
    )

    private fun bandOf(oldLines: List<OcrLine>): Band {
        val usable = oldLines.map { it.box }.filter { it.isUsable() }
        val (left, right) = textColumn(oldLines)
        val top: Float
        val bottom: Float
        if (usable.isEmpty()) {
            top = 0.06f
            bottom = 0.94f
        } else {
            top = usable.minOf { it.top }.coerceIn(0.02f, 0.25f)
            bottom = usable.maxOf { it.bottom }.coerceIn(0.75f, 0.98f)
        }
        val safeBottom = max(bottom, top + 0.2f)
        val medianHeight = usable
            .map { it.height }
            .sorted()
            .let { heights -> if (heights.isEmpty()) 0.016f else heights[heights.size / 2] }
            .coerceIn(0.008f, 0.03f)
        return Band(left, right, top, safeBottom, medianHeight, usable)
    }

    /** Spreads [count] boxes evenly from top to bottom of the original text area. */
    fun autoPlacedBoxes(oldLines: List<OcrLine>, count: Int): List<NormalizedBox> {
        if (count <= 0) return emptyList()
        val band = bandOf(oldLines)
        val top = band.top
        val safeBottom = band.bottom
        val boxHeight = band.medianHeight
        val bandHeight = max(0.01f, safeBottom - top)
        val step = if (count == 1) 0f else (bandHeight - boxHeight) / (count - 1)
        return (0 until count).map { index ->
            val rawTop = top + index * step
            boxAt(rawTop, boxHeight, band.left, band.right)
        }
    }

    /**
     * True when many line boxes overlap each other heavily. This is the shape
     * of a broken layout that squeezed edited lines into the top margin.
     */
    fun looksPiled(lines: List<OcrLine>): Boolean {
        val usable = lines.filter { it.text.isNotBlank() && it.box.isUsable() }
        if (usable.size < 5) return false
        var piled = 0
        for (i in usable.indices) {
            var siblings = 0
            for (j in usable.indices) {
                if (i == j) continue
                if (overlapFraction(usable[i].box, usable[j].box) > 0.6f) siblings += 1
            }
            if (siblings >= 2) piled += 1
        }
        return piled >= 5 && piled * 2 >= usable.size
    }

    /** Gives piled boxes an even spread again, keeping the text order. */
    fun repairPiledBoxes(page: PdfPage): PdfPage {
        if (!looksPiled(page.lines)) return page
        val boxes = autoPlacedBoxes(page.lines, page.lines.size)
        val fixed = page.lines.mapIndexed { index, line ->
            OcrLine(
                id = line.id,
                text = line.text,
                box = boxes.getOrElse(index) { line.box },
                words = emptyList(),
                cornerPoints = emptyList(),
            )
        }
        return page.copy(lines = fixed, layoutFallback = false)
    }

    private fun overlapFraction(a: NormalizedBox, b: NormalizedBox): Float {
        val width = min(a.right, b.right) - max(a.left, b.left)
        val height = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (width <= 0f || height <= 0f) return 0f
        val area = max(0.000001f, a.width * a.height)
        return (width * height) / area
    }

    /**
     * Spreads every line evenly over the page text area. Used only when a page
     * has no OCR geometry at all (for example, a page with no text lines yet).
     */
    fun spread(
        oldLines: List<OcrLine>,
        texts: List<String>,
        pageIndex: Int,
        idPrefix: String,
    ): List<OcrLine> {
        val boxes = autoPlacedBoxes(oldLines, texts.size)
        return texts.mapIndexed { index, text ->
            OcrLine(
                id = "p$pageIndex-$idPrefix-$index",
                text = text,
                box = boxes[index],
                words = emptyList(),
            )
        }
    }

    private fun boxAt(rawTop: Float, height: Float, left: Float, right: Float): NormalizedBox {
        val top = rawTop.coerceIn(0f, max(0f, 1f - height))
        return NormalizedBox(left, top, right, (top + height).coerceAtMost(1f))
    }
}

enum class BoxDragMode { MOVE, RESIZE }

/** Pure move and resize math for a preview text box. */
object BoxEditor {
    const val MIN_WIDTH = 0.015f
    const val MIN_HEIGHT = 0.006f

    fun move(box: NormalizedBox, dx: Float, dy: Float): NormalizedBox {
        if (!box.isUsable()) return box
        val width = box.width
        val height = box.height
        val newLeft = (box.left + dx).coerceIn(0f, max(0f, 1f - width))
        val newTop = (box.top + dy).coerceIn(0f, max(0f, 1f - height))
        return NormalizedBox(
            left = newLeft,
            top = newTop,
            right = (newLeft + width).coerceAtMost(1f),
            bottom = (newTop + height).coerceAtMost(1f),
        )
    }

    fun resize(box: NormalizedBox, dx: Float, dy: Float): NormalizedBox {
        if (!box.isUsable()) return box
        val right = (box.right + dx).coerceIn(box.left + MIN_WIDTH, 1f)
        val bottom = (box.bottom + dy).coerceIn(box.top + MIN_HEIGHT, 1f)
        return NormalizedBox(box.left, box.top, right, bottom)
    }

    /**
     * Moves a box up or down only. Its left and right edges snap to the page
     * text column, so every box stays aligned side to side.
     */
    fun moveVertical(box: NormalizedBox, dy: Float, columnLeft: Float, columnRight: Float): NormalizedBox {
        val left = columnLeft.coerceIn(0f, 0.9f)
        val right = columnRight.coerceIn(left + MIN_WIDTH, 1f)
        val height = if (box.isUsable()) box.height else 0.02f
        val top = (box.top + dy).coerceIn(0f, max(0f, 1f - height))
        return NormalizedBox(left, top, right, (top + height).coerceAtMost(1f))
    }

    /**
     * Changes only the height from the bottom edge. The top edge and the side
     * edges stay locked to the page text column.
     */
    fun resizeVertical(box: NormalizedBox, dy: Float, columnLeft: Float, columnRight: Float): NormalizedBox {
        val left = columnLeft.coerceIn(0f, 0.9f)
        val right = columnRight.coerceIn(left + MIN_WIDTH, 1f)
        val top = box.top.coerceIn(0f, max(0f, 1f - MIN_HEIGHT))
        val bottom = (box.bottom + dy).coerceIn(top + MIN_HEIGHT, 1f)
        return NormalizedBox(left, top, right, bottom)
    }

    /**
     * Moves a rotated line quad by a normalized offset. The tilt and size stay
     * the same, and the quad stays inside the page.
     */
    fun moveLine(line: OcrLine, dx: Float, dy: Float): OcrLine {
        val quad = line.quad ?: return line
        val pts = quad.points()
        val minX = pts.minOf { it.x }
        val maxX = pts.maxOf { it.x }
        val minY = pts.minOf { it.y }
        val maxY = pts.maxOf { it.y }
        val allowLeft = -minX
        val allowRight = 1f - maxX
        val allowTop = -minY
        val allowBottom = 1f - maxY
        val shiftX = if (allowLeft <= allowRight) dx.coerceIn(allowLeft, allowRight) else dx
        val shiftY = if (allowTop <= allowBottom) dy.coerceIn(allowTop, allowBottom) else dy
        if (shiftX == 0f && shiftY == 0f) return line
        val moved = NormalizedQuad(
            topLeft = NormalizedPoint(quad.topLeft.x + shiftX, quad.topLeft.y + shiftY),
            topRight = NormalizedPoint(quad.topRight.x + shiftX, quad.topRight.y + shiftY),
            bottomRight = NormalizedPoint(quad.bottomRight.x + shiftX, quad.bottomRight.y + shiftY),
            bottomLeft = NormalizedPoint(quad.bottomLeft.x + shiftX, quad.bottomLeft.y + shiftY),
        )
        if (!moved.isUsable()) return line
        return line.copy(
            box = moved.boundingBox,
            cornerPoints = moved.points(),
            words = transformWordsBetweenQuads(line.words.orEmpty(), quad, moved),
        )
    }

    /**
     * Changes the height of a rotated line quad along its own down direction,
     * keeping the top edge fixed. The drag uses the vertical page delta [dy].
     */
    fun resizeLine(line: OcrLine, dy: Float): OcrLine {
        val quad = line.quad ?: return line
        val topX = quad.topRight.x - quad.topLeft.x
        val topY = quad.topRight.y - quad.topLeft.y
        val width = hypot(topX, topY)
        if (!(width > 0.0001f)) return line
        val ux = topX / width
        val uy = topY / width
        // Down direction: the image-space normal that points into the box.
        val vx = -uy
        val vy = ux
        val leftHeight = (quad.bottomLeft.x - quad.topLeft.x) * vx + (quad.bottomLeft.y - quad.topLeft.y) * vy
        val rightHeight = (quad.bottomRight.x - quad.topRight.x) * vx + (quad.bottomRight.y - quad.topRight.y) * vy
        val currentHeight = (leftHeight + rightHeight) / 2f
        if (!(currentHeight > 0.0001f)) return line
        val delta = if (abs(vy) > 0.15f) dy / vy else dy
        val maxHeight = min(
            maxTravelInsidePage(quad.topLeft.x, quad.topLeft.y, vx, vy),
            maxTravelInsidePage(quad.topRight.x, quad.topRight.y, vx, vy),
        )
        val limit = max(MIN_HEIGHT, maxHeight)
        val newHeight = (currentHeight + delta).coerceIn(MIN_HEIGHT, limit)
        if (abs(newHeight - currentHeight) < 0.000001f) return line
        val resized = NormalizedQuad(
            topLeft = quad.topLeft,
            topRight = quad.topRight,
            bottomRight = NormalizedPoint(quad.topRight.x + vx * newHeight, quad.topRight.y + vy * newHeight),
            bottomLeft = NormalizedPoint(quad.topLeft.x + vx * newHeight, quad.topLeft.y + vy * newHeight),
        )
        if (!resized.isUsable()) return line
        return line.copy(
            box = resized.boundingBox,
            cornerPoints = resized.points(),
            words = transformWordsBetweenQuads(line.words.orEmpty(), quad, resized),
        )
    }

    private fun maxTravelInsidePage(x: Float, y: Float, vx: Float, vy: Float): Float {
        var limit = Float.MAX_VALUE
        if (vx > 0.00001f) limit = min(limit, (1f - x) / vx)
        else if (vx < -0.00001f) limit = min(limit, (0f - x) / vx)
        if (vy > 0.00001f) limit = min(limit, (1f - y) / vy)
        else if (vy < -0.00001f) limit = min(limit, (0f - y) / vy)
        return max(0f, limit)
    }

    /**
     * Maps word boxes and word corners from one line quad to another with the
     * same affine transform (move, height change, or both), so search hits stay
     * on the words after a rotated box is dragged.
     */
    fun transformWordsBetweenQuads(
        words: List<OcrWord>,
        oldQuad: NormalizedQuad,
        newQuad: NormalizedQuad,
    ): List<OcrWord> {
        if (words.isEmpty()) return emptyList()
        val oldUX = oldQuad.topRight.x - oldQuad.topLeft.x
        val oldUY = oldQuad.topRight.y - oldQuad.topLeft.y
        val oldVX = oldQuad.bottomLeft.x - oldQuad.topLeft.x
        val oldVY = oldQuad.bottomLeft.y - oldQuad.topLeft.y
        val oldW = hypot(oldUX, oldUY)
        val oldH = hypot(oldVX, oldVY)
        if (!(oldW > 0.0001f) || !(oldH > 0.0001f)) return emptyList()
        val newUX = newQuad.topRight.x - newQuad.topLeft.x
        val newUY = newQuad.topRight.y - newQuad.topLeft.y
        val newVX = newQuad.bottomLeft.x - newQuad.topLeft.x
        val newVY = newQuad.bottomLeft.y - newQuad.topLeft.y

        fun mapPoint(point: NormalizedPoint): NormalizedPoint {
            val rx = point.x - oldQuad.topLeft.x
            val ry = point.y - oldQuad.topLeft.y
            val along = (rx * oldUX + ry * oldUY) / (oldW * oldW)
            val down = (rx * oldVX + ry * oldVY) / (oldH * oldH)
            return NormalizedPoint(
                (newQuad.topLeft.x + newUX * along + newVX * down).coerceIn(0f, 1f),
                (newQuad.topLeft.y + newUY * along + newVY * down).coerceIn(0f, 1f),
            )
        }

        val mapped = words.map { word ->
            val source = word.quad?.points() ?: run {
                val box = word.box
                listOf(
                    NormalizedPoint(box.left, box.top),
                    NormalizedPoint(box.right, box.top),
                    NormalizedPoint(box.right, box.bottom),
                    NormalizedPoint(box.left, box.bottom),
                )
            }
            val corners = source.map(::mapPoint)
            val quad = normalizedQuadFromPoints(corners)
            val box = quad?.boundingBox ?: run {
                val xs = corners.map { it.x }
                val ys = corners.map { it.y }
                NormalizedBox(xs.min(), ys.min(), xs.max(), ys.max()).clamped()
            }
            if (!box.isUsable()) return emptyList()
            OcrWord(
                text = word.text,
                box = box,
                cornerPoints = if (quad != null) quad.points() else emptyList(),
            )
        }
        return if (mapped.all { it.box.isUsable() }) mapped else emptyList()
    }

    /**
     * Moves or scales word boxes together with their line box, so search hits
     * stay on the words after a box is dragged in the preview.
     */
    fun transformWords(
        words: List<OcrWord>,
        oldLineBox: NormalizedBox,
        newLineBox: NormalizedBox,
    ): List<OcrWord> {
        if (words.isEmpty() || !oldLineBox.isUsable() || !newLineBox.isUsable()) return emptyList()
        val sx = newLineBox.width / oldLineBox.width
        val sy = newLineBox.height / oldLineBox.height
        val moved = words.map { word ->
            val box = NormalizedBox(
                left = (newLineBox.left + (word.box.left - oldLineBox.left) * sx).coerceIn(0f, 1f),
                top = (newLineBox.top + (word.box.top - oldLineBox.top) * sy).coerceIn(0f, 1f),
                right = (newLineBox.left + (word.box.right - oldLineBox.left) * sx).coerceIn(0f, 1f),
                bottom = (newLineBox.top + (word.box.bottom - oldLineBox.top) * sy).coerceIn(0f, 1f),
            )
            word.copy(box = box)
        }
        return if (moved.all { it.box.isUsable() }) moved else emptyList()
    }
}
