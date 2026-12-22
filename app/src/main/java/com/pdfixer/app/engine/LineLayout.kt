package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import kotlin.math.abs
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
                        // Boxes overlap or touch: fall back to an even spread between them.
                        val topEdge = max(prevBox.bottom, gapTop)
                        val bottomEdge = max(topEdge + height * 0.5f, nextBox.top)
                        for (k in 0 until count) {
                            val center = topEdge + (bottomEdge - topEdge) * (k + 1).toFloat() / (count + 1).toFloat()
                            boxes[start + k] = boxAt(center - height / 2f, height, band.left, band.right)
                        }
                    }
                }
                prevBox != null -> {
                    val ceiling = 0.985f - height
                    val step = minOf(
                        height * 1.25f,
                        ((ceiling - prevBox.bottom) / count).coerceAtLeast(0.002f),
                    )
                    for (k in 0 until count) {
                        boxes[start + k] = boxAt(prevBox.bottom + step * (k + 1), height, band.left, band.right)
                    }
                }
                nextBox != null -> {
                    val step = minOf(
                        height * 1.25f,
                        ((nextBox.top - 0.015f) / (count + 1)).coerceAtLeast(0.002f),
                    )
                    for (k in 0 until count) {
                        val top = nextBox.top - height - step * (count - k)
                        boxes[start + k] = boxAt(top, height, band.left, band.right)
                    }
                }
                else -> return autoPlacedBoxes(oldLines, m)
            }
            start = end
        }
        return boxes.map { it?.clamped() ?: bandOf(oldLines).let { NormalizedBox(it.left, it.top, it.right, it.top + it.medianHeight) } }
    }

    /** Keeps old boxes and word boxes for matching lines; used for normal text edits. */
    fun autoPlaced(
        oldLines: List<OcrLine>,
        texts: List<String>,
        pageIndex: Int,
        idPrefix: String,
    ): List<OcrLine> {
        val boxes = alignBoxes(oldLines, texts)
        val oldByText = oldLines.groupBy { normalize(it.text) }
        return texts.mapIndexed { index, text ->
            val box = boxes[index]
            val keptWords = oldByText[normalize(text)]
                ?.firstOrNull { it.box == box }
                ?.words
                .orEmpty()
            OcrLine(
                id = "p$pageIndex-$idPrefix-$index",
                text = text,
                box = box,
                words = keptWords,
            )
        }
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
