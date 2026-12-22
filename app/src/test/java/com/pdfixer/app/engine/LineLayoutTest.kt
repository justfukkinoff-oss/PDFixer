package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineLayoutTest {

    private fun oldLines(count: Int): List<OcrLine> = (0 until count).map { index ->
        OcrLine(
            id = "l$index",
            text = "Line $index",
            box = NormalizedBox(0.1f, 0.08f + index * 0.05f, 0.9f, 0.12f + index * 0.05f),
        )
    }

    @Test
    fun autoPlacedBoxesFitInsideThePageInReadingOrder() {
        val lines = oldLines(10)
        val boxes = LineLayout.autoPlacedBoxes(lines, 15)

        assertEquals(15, boxes.size)
        var previousTop = -1f
        for (box in boxes) {
            assertTrue("Box should be usable: $box", box.isUsable())
            assertTrue(box.left >= 0f && box.right <= 1f)
            assertTrue(box.top >= 0f && box.bottom <= 1f)
            assertTrue("Keeps the OCR line height", box.height <= 0.031f)
            assertTrue("Boxes move down the page", box.top > previousTop)
            previousTop = box.top
        }
    }

    @Test
    fun autoPlacedBoxesUseSafeDefaultsForAnEmptyPage() {
        val boxes = LineLayout.autoPlacedBoxes(emptyList(), 4)
        assertEquals(4, boxes.size)
        assertTrue(boxes.all { it.isUsable() })
        assertTrue(boxes.first().top >= 0.05f)
        assertTrue(boxes.last().bottom <= 0.95f)
    }

    @Test
    fun autoPlacedKeepsTextAndStableIds() {
        val lines = LineLayout.autoPlaced(oldLines(3), listOf("one", "two"), pageIndex = 7, idPrefix = "doc")
        assertEquals(listOf("one", "two"), lines.map { it.text })
        assertEquals(listOf("p7-doc-0", "p7-doc-1"), lines.map { it.id })
    }

    @Test
    fun movingABoxKeepsItsSizeAndStaysOnThePage() {
        val box = NormalizedBox(0.1f, 0.2f, 0.5f, 0.24f)
        val moved = BoxEditor.move(box, 0.1f, -0.05f)
        assertEquals(0.2f, moved.left, 0.0001f)
        assertEquals(0.6f, moved.right, 0.0001f)
        assertEquals(0.15f, moved.top, 0.0001f)
        assertEquals(0.19f, moved.bottom, 0.0001f)

        val clampedRight = BoxEditor.move(box, 5f, 5f)
        assertEquals(1f, clampedRight.right, 0.0001f)
        assertEquals(1f, clampedRight.bottom, 0.0001f)
        assertEquals(box.width, clampedRight.width, 0.0001f)

        val clampedLeft = BoxEditor.move(box, -5f, -5f)
        assertEquals(0f, clampedLeft.left, 0.0001f)
        assertEquals(0f, clampedLeft.top, 0.0001f)
    }

    @Test
    fun resizingKeepsTheTopLeftCornerAndEnforcesAMinimumSize() {
        val box = NormalizedBox(0.1f, 0.2f, 0.5f, 0.3f)
        val bigger = BoxEditor.resize(box, 0.2f, 0.1f)
        assertEquals(0.1f, bigger.left, 0.0001f)
        assertEquals(0.2f, bigger.top, 0.0001f)
        assertEquals(0.7f, bigger.right, 0.0001f)
        assertEquals(0.4f, bigger.bottom, 0.0001f)

        val tiny = BoxEditor.resize(box, -5f, -5f)
        assertEquals(box.left + BoxEditor.MIN_WIDTH, tiny.right, 0.0001f)
        assertEquals(box.top + BoxEditor.MIN_HEIGHT, tiny.bottom, 0.0001f)

        val huge = BoxEditor.resize(box, 5f, 5f)
        assertEquals(1f, huge.right, 0.0001f)
        assertEquals(1f, huge.bottom, 0.0001f)
    }

    @Test
    fun removingFirstLinesKeepsTheBoxesOfTheRemainingLines() {
        val old = oldLines(5)
        val newTexts = listOf("Line 2", "Line 3", "Line 4")
        val boxes = LineLayout.alignBoxes(old, newTexts)

        assertEquals(3, boxes.size)
        assertEquals(old[2].box, boxes[0])
        assertEquals(old[3].box, boxes[1])
        assertEquals(old[4].box, boxes[2])
    }

    @Test
    fun newLineIsPlacedBetweenItsNeighboursWithoutMovingThem() {
        val old = oldLines(3)
        val boxes = LineLayout.alignBoxes(old, listOf("Line 0", "A new line", "Line 1", "Line 2"))

        assertEquals(4, boxes.size)
        assertEquals(old[0].box, boxes[0])
        assertEquals(old[1].box, boxes[2])
        assertEquals(old[2].box, boxes[3])
        val inserted = boxes[1]
        assertTrue("Inserted line should sit below Line 0", inserted.top >= old[0].box.bottom - 0.0001f)
        assertTrue("Inserted line should sit above Line 1", inserted.bottom <= old[1].box.top + 0.0001f)
        assertTrue(inserted.isUsable())
    }

    @Test
    fun fullyRewrittenPageStillGetsUsableBoxes() {
        val old = oldLines(3)
        val boxes = LineLayout.alignBoxes(old, listOf("Completely", "different", "words", "here"))

        assertEquals(4, boxes.size)
        var previousTop = -1f
        for (box in boxes) {
            assertTrue(box.isUsable())
            assertTrue(box.top > previousTop)
            assertEquals(0.1f, box.left, 0.0001f)
            assertEquals(0.9f, box.right, 0.0001f)
            previousTop = box.top
        }
        assertTrue(LineLayout.alignBoxes(old, emptyList()).isEmpty())
    }

    @Test
    fun movingAVerticalBoxLocksItsSideEdgesToTheTextColumn() {
        val box = NormalizedBox(0.2f, 0.2f, 0.6f, 0.25f)
        val moved = BoxEditor.moveVertical(box, -0.1f, 0.05f, 0.95f)

        assertEquals(0.05f, moved.left, 0.0001f)
        assertEquals(0.95f, moved.right, 0.0001f)
        assertEquals(0.1f, moved.top, 0.0001f)
        assertEquals(0.15f, moved.bottom, 0.0001f)

        val clamped = BoxEditor.moveVertical(box, 5f, 0.05f, 0.95f)
        assertEquals(1f, clamped.bottom, 0.0001f)
        assertEquals(0.05f, clamped.left, 0.0001f)
        assertEquals(0.95f, clamped.right, 0.0001f)
    }

    @Test
    fun resizingAVerticalBoxChangesOnlyItsHeightAndKeepsTheSidesLocked() {
        val box = NormalizedBox(0.2f, 0.2f, 0.6f, 0.3f)
        val taller = BoxEditor.resizeVertical(box, 0.1f, 0.05f, 0.95f)

        assertEquals(0.05f, taller.left, 0.0001f)
        assertEquals(0.95f, taller.right, 0.0001f)
        assertEquals(0.2f, taller.top, 0.0001f)
        assertEquals(0.4f, taller.bottom, 0.0001f)

        val tiny = BoxEditor.resizeVertical(box, -5f, 0.05f, 0.95f)
        assertEquals(0.2f, tiny.top, 0.0001f)
        assertEquals(0.2f + BoxEditor.MIN_HEIGHT, tiny.bottom, 0.0001f)
        assertEquals(0.05f, tiny.left, 0.0001f)
        assertEquals(0.95f, tiny.right, 0.0001f)
    }
}
