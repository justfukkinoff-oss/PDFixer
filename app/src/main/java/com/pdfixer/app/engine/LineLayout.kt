package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import kotlin.math.max
import kotlin.math.min

/**
 * Places text lines when an edit changed the number of lines on a page.
 *
 * Every line always gets a real box inside the original text area. The boxes
 * keep the normal OCR line height, so the preview shows one shaded box per
 * line that the user can drag or resize. The exporter uses these boxes for the
 * invisible searchable text.
 *
 * Pure Kotlin, so the math is unit tested on the JVM.
 */
object LineLayout {

    fun syntheticBox(): NormalizedBox = NormalizedBox(0.05f, 0.05f, 0.95f, 0.072f)

    fun autoPlacedBoxes(oldLines: List<OcrLine>, count: Int): List<NormalizedBox> {
        if (count <= 0) return emptyList()
        val usable = oldLines.map { it.box }.filter { it.isUsable() }
        val left: Float
        val right: Float
        val top: Float
        val bottom: Float
        if (usable.isEmpty()) {
            left = 0.05f
            right = 0.95f
            top = 0.06f
            bottom = 0.94f
        } else {
            left = usable.minOf { it.left }.coerceIn(0f, 0.35f)
            right = usable.maxOf { it.right }.coerceIn(0.65f, 1f)
            top = usable.minOf { it.top }.coerceIn(0.02f, 0.25f)
            bottom = usable.maxOf { it.bottom }.coerceIn(0.75f, 0.98f)
        }
        val safeRight = max(right, min(1f, left + 0.4f))
        val safeBottom = max(bottom, top + 0.2f)
        val medianHeight = usable
            .map { it.height }
            .sorted()
            .let { heights -> if (heights.isEmpty()) 0.016f else heights[heights.size / 2] }
        val boxHeight = medianHeight.coerceIn(0.008f, 0.03f)
        val band = max(0.01f, safeBottom - top)
        val step = if (count == 1) 0f else (band - boxHeight) / (count - 1)
        return (0 until count).map { index ->
            val rawTop = top + index * step
            val y = rawTop.coerceIn(top, max(top, safeBottom - boxHeight))
            NormalizedBox(left, y, safeRight, (y + boxHeight).coerceAtMost(1f))
        }
    }

    fun autoPlaced(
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
            )
        }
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
}
