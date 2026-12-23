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
 * Places text lines when an edit changed the number of lines on a page.
 *
 * Every line always gets a real box inside the original text area. Lines that
 * still match an old line keep that old line's box, so removing a header does
 * not move the text below it. New or rewritten lines are placed between their
 * nearest matched neighbours. When nothing matches, the lines are spread over
 * the page text area.
 *
 * Pure Kotlin, so the math is unit tested on the JVM.
 */
object LineLayout {

    fun syntheticBox(): NormalizedBox = NormalizedBox(0.05f, 0.05f, 0.95f, 0.072f)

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
     * Boxes for [newTexts] that keep the old box of every line that matches an
     * old line. Removed lines leave no gap: the text below keeps its own box.
     * New or edited lines fill the space between their nearest matched lines.
     */
    fun alignBoxes(oldLines: List<OcrLine>, newTexts: List<String>): List<NormalizedBox> {
        if (newTexts.isEmpty()) return emptyList()
        if (oldLines.isEmpty()) return autoPlacedBoxes(oldLines, newTexts.size)
        if (oldLines.size == newTexts.size) {
            val boxes = oldLines.map { it.box }
            if (boxes.all { it.isUsable() }) return boxes
            return autoPlacedBoxes(oldLines, newTexts.size)
        }
        val n = oldLines.size
        val m = newTexts.size
        val oldNorm = oldLines.map { normalize(it.text) }
        val newNorm = newTexts.map { normalize(it) }
        val allowFuzzy = n <= 140 && m <= 140
        val score = Array(n) { i -> FloatArray(m) { j -> matchScore(oldNorm[i], newNorm[j], allowFuzzy) } }
        val dp = Array(n + 1) { FloatArray(m + 1) }
        for (i in 1..n) {
            for (j in 1..m) {
                var best = max(dp[i - 1][j], dp[i][j - 1])
                val s = score[i - 1][j - 1]
                if (s > 0f) best = max(best, dp[i - 1][j - 1] + s)
                dp[i][j] = best
            }
        }
        val anchorOld = IntArray(m) { -1 }
        var i = n
        var j = m
        while (i > 0 && j > 0) {
            val s = score[i - 1][j - 1]
            if (s > 0f && abs(dp[i][j] - (dp[i - 1][j - 1] + s)) < 0.0001f) {
                if (oldLines[i - 1].box.isUsable()) anchorOld[j - 1] = i - 1
                i -= 1
                j -= 1
            } else if (dp[i - 1][j] >= dp[i][j - 1]) {
                i -= 1
            } else {
                j -= 1
            }
        }
        if (anchorOld.none { it >= 0 }) return autoPlacedBoxes(oldLines, m)

        val band = bandOf(oldLines)
        val height = band.medianHeight
        val boxes = arrayOfNulls<NormalizedBox>(m)
        for (index in 0 until m) {
            val oldIndex = anchorOld[index]
            if (oldIndex >= 0) boxes[index] = oldLines[oldIndex].box.clamped()
        }
        var start = 0
        while (start < m) {
            if (boxes[start] != null) {
                start += 1
                continue
            }
            var end = start
            while (end < m && boxes[end] == null) end += 1
            val count = end - start
            val prevBox = if (start > 0) boxes[start - 1] else null
            val nextBox = if (end < m) boxes[end] else null
            val prevOld = if (start > 0) anchorOld[start - 1] else -1
            val nextOld = if (end < m) anchorOld[end] else -1
            when {
                prevBox != null && nextBox != null && prevOld >= 0 && nextOld > prevOld &&
                    nextOld - prevOld - 1 == count &&
                    (prevOld + 1 until nextOld).all { oldLines[it].box.isUsable() } -> {
                    // Same number of rewritten lines between two anchors: keep their old boxes.
                    for (k in 0 until count) {
                        boxes[start + k] = oldLines[prevOld + 1 + k].box.clamped()
                    }
                }
                prevBox != null && nextBox != null -> {
                    val gapTop = prevBox.bottom
                    val gapBottom = nextBox.top
                    val gapHeight = gapBottom - gapTop
                    val minSlot = BoxEditor.MIN_HEIGHT
                    if (gapHeight >= count * minSlot) {
                        // Fit the new lines in the free space between the two anchors.
                        val slot = gapHeight / count
                        val boxHeight = min(height, slot * 0.9f)
                        for (k in 0 until count) {
                            val center = gapTop + slot * (k + 0.5f)
                            boxes[start + k] = boxAt(center - boxHeight / 2f, boxHeight, band.left, band.right)
                        }
                    } else {
                        // No room between the anchors. Spread the whole page evenly
                        // instead of stacking boxes on top of each other.
                        return autoPlacedBoxes(oldLines, m)
                    }
                }
                nextBox != null -> {
                    // New lines before the first matched line. They must fit in the
                    // space above it with no overlap. If they do not fit, never
                    // squeeze them into the top margin: spread the page again.
                    val topLimit = band.top
                    val bottomLimit = nextBox.top - ANCHOR_GAP
                    val available = bottomLimit - topLimit
                    val needed = height * count + height * 0.1f * (count - 1)
                    if (available < needed) return autoPlacedBoxes(oldLines, m)
                    val step = if (count <= 1) 0f else min(height * 1.25f, (available - height) / (count - 1))
                    for (k in 0 until count) {
                        val top = bottomLimit - height - step * (count - 1 - k)
                        boxes[start + k] = boxAt(top, height, band.left, band.right)
                    }
                }
                prevBox != null -> {
                    // New lines after the last matched line. They must fit below it.
                    val topLimit = prevBox.bottom + ANCHOR_GAP
                    val available = 0.985f - topLimit
                    val needed = height * count + height * 0.1f * (count - 1)
                    if (available < needed) return autoPlacedBoxes(oldLines, m)
                    val step = if (count <= 1) 0f else min(height * 1.25f, (available - height) / (count - 1))
                    for (k in 0 until count) {
                        val top = topLimit + step * k
                        boxes[start + k] = boxAt(top, height, band.left, band.right)
                    }
                }
                else -> return autoPlacedBoxes(oldLines, m)
            }
            start = end
        }
        return boxes.map { it?.clamped() ?: bandOf(oldLines).let { NormalizedBox(it.left, it.top, it.right, it.top + it.medianHeight) } }
    }

    /**
     * Keeps old boxes and word boxes for matching lines; used for normal edits.
     *
     * With [isRedactionMode] true, boxes never move: line [index] stays bound to
     * old line [index] (extra lines reuse the last old anchor). This keeps every
     * edited string inside its original physical box.
     */
    fun autoPlaced(
        oldLines: List<OcrLine>,
        texts: List<String>,
        pageIndex: Int,
        idPrefix: String,
        isRedactionMode: Boolean = false,
    ): List<OcrLine> {
        if (isRedactionMode) {
            val fallback = oldLines.firstOrNull { it.box.isUsable() }?.box ?: syntheticBox()
            return texts.mapIndexed { index, text ->
                val anchor = oldLines.getOrNull(index) ?: oldLines.lastOrNull()
                val anchorBox = anchor?.box?.takeIf { it.isUsable() } ?: fallback
                OcrLine(
                    id = "p$pageIndex-$idPrefix-$index",
                    text = text,
                    box = anchorBox,
                    words = anchor?.words.orEmpty(),
                    cornerPoints = anchor?.cornerPoints.orEmpty(),
                )
            }
        }
        val boxes = alignBoxes(oldLines, texts)
        return texts.mapIndexed { index, text ->
            val box = boxes[index]
            val anchor = oldLines.firstOrNull { sameBox(it.box, box) }
            OcrLine(
                id = "p$pageIndex-$idPrefix-$index",
                text = text,
                box = box,
                words = anchor?.words.orEmpty(),
                cornerPoints = anchor?.cornerPoints.orEmpty(),
            )
        }
    }

    private fun sameBox(a: NormalizedBox, b: NormalizedBox): Boolean =
        abs(a.left - b.left) < 0.00002f &&
            abs(a.top - b.top) < 0.00002f &&
            abs(a.right - b.right) < 0.00002f &&
            abs(a.bottom - b.bottom) < 0.00002f

    /**
     * True when many line boxes overlap each other heavily. This is the shape
     * of a broken auto-layout that squeezed edited lines into the top margin.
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

    /** Spreads every line evenly over the page text area again, ignoring old boxes. */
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

    private const val ANCHOR_GAP = 0.003f

    private fun normalize(text: String): String =
        text.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun matchScore(a: String, b: String, allowFuzzy: Boolean): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        val shorter = min(a.length, b.length)
        val longer = max(a.length, b.length)
        if (shorter >= 4 && longer <= shorter * 3 && (a.contains(b) || b.contains(a))) return 0.72f
        if (!allowFuzzy) return 0f
        if (shorter.toFloat() / longer < 0.6f) return 0f
        if (longer > 160) return 0f
        val distance = editDistance(a, b)
        val similarity = 1f - distance.toFloat() / longer.toFloat()
        return if (similarity >= 0.68f) similarity else 0f
    }

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                current[j] = min(
                    min(current[j - 1] + 1, previous[j] + 1),
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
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
