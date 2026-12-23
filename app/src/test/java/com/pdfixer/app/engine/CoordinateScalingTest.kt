package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PdfRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateScalingTest {

    @Test
    fun pixelBoxNormalizesAgainstBitmapSize() {
        val box = CoordinateMapper.pixelBoxToNormalized(
            leftPx = 200,
            topPx = 300,
            rightPx = 1000,
            bottomPx = 450,
            bitmapWidth = 2000,
            bitmapHeight = 3000,
        )
        assertEquals(0.1f, box.left, 0.0001f)
        assertEquals(0.1f, box.top, 0.0001f)
        assertEquals(0.5f, box.right, 0.0001f)
        assertEquals(0.15f, box.bottom, 0.0001f)
    }

    @Test
    fun normalizedTopLeftBoxMapsToPdfBottomLeftRect() {
        val box = NormalizedBox(left = 0.1f, top = 0.1f, right = 0.5f, bottom = 0.2f)
        val rect = CoordinateMapper.normalizedBoxToPdfRect(box, pageWidthPt = 612f, pageHeightPt = 792f)

        assertEquals(61.2f, rect.left, 0.001f)
        assertEquals(306f, rect.right, 0.001f)
        assertEquals(633.6f, rect.bottom, 0.001f)
        assertEquals(712.8f, rect.top, 0.001f)
        assertEquals(244.8f, rect.width, 0.001f)
        assertEquals(79.2f, rect.height, 0.001f)
    }

    @Test
    fun normalizedBoxSurvivesPdfRoundTrip() {
        val original = NormalizedBox(left = 0.12f, top = 0.25f, right = 0.87f, bottom = 0.31f)
        val rect = CoordinateMapper.normalizedBoxToPdfRect(original, 612f, 792f)
        val roundTrip = CoordinateMapper.pdfRectToNormalized(rect, 612f, 792f)

        assertEquals(original.left, roundTrip.left, 0.0001f)
        assertEquals(original.top, roundTrip.top, 0.0001f)
        assertEquals(original.right, roundTrip.right, 0.0001f)
        assertEquals(original.bottom, roundTrip.bottom, 0.0001f)
    }

    @Test
    fun bitmapToPdfScaleDiffersPerAxisWhenAspectDiffers() {
        val (sx, sy) = CoordinateMapper.bitmapToPdfScale(2000, 3000, 612f, 792f)
        assertEquals(0.306f, sx, 0.0001f)
        assertEquals(0.264f, sy, 0.0001f)

        // At 300 DPI an A4-like PDF page gives a 0.24 scale on both axes.
        val a4 = PdfRect(0f, 0f, 612f, 792f)
        val (a4x, a4y) = CoordinateMapper.bitmapToPdfScale(2550, 3300, a4.right, a4.top)
        assertEquals(0.24f, a4x, 0.0001f)
        assertEquals(0.24f, a4y, 0.0001f)
    }

    @Test
    fun bitmapSizeForDpiCoversTheWhole200To300RangeAndClampsOutsideIt() {
        assertEquals(1700 to 2200, CoordinateMapper.bitmapSizeForDpi(612f, 792f, 200))
        assertEquals(2125 to 2750, CoordinateMapper.bitmapSizeForDpi(612f, 792f, 250))
        assertEquals(2550 to 3300, CoordinateMapper.bitmapSizeForDpi(612f, 792f, 300))

        assertEquals(1700 to 2200, CoordinateMapper.bitmapSizeForDpi(612f, 792f, 120))
        assertEquals(2550 to 3300, CoordinateMapper.bitmapSizeForDpi(612f, 792f, 600))
    }

    @Test
    fun ocrSizeLeavesNormalPagesAtTheRequestedDpi() {
        for (dpi in listOf(200, 250, 300)) {
            assertEquals(
                CoordinateMapper.bitmapSizeForDpi(612f, 792f, dpi),
                CoordinateMapper.bitmapSizeForOcr(612f, 792f, dpi),
            )
        }
    }

    @Test
    fun ocrSizeEnlargesTinyCompressedPagesAndKeepsAspectRatio() {
        val (width, height) = CoordinateMapper.bitmapSizeForOcr(20f, 30f, 250)

        assertTrue("At least 1280 px on the long side", maxOf(width, height) >= 1280)
        assertTrue("At least 64 px on the short side", minOf(width, height) >= 64)
        assertEquals(20f / 30f, width.toFloat() / height.toFloat(), 0.01f)
    }

    @Test
    fun ocrSizeEnlargesVeryTinyPagesToASafeSquare() {
        val (width, height) = CoordinateMapper.bitmapSizeForOcr(1f, 1f, 200)

        assertTrue(width >= 64)
        assertTrue(height >= 64)
        assertEquals(1280, maxOf(width, height))
    }

    @Test
    fun overlayUsesOriginalLineBoxesWhenLayoutIsReliable() {
        val page = PdfPage(
            index = 1,
            imagePath = "/tmp/page_001.jpg",
            widthPx = 2550,
            heightPx = 3300,
            widthPt = 612f,
            heightPt = 792f,
            lines = listOf(
                OcrLine("p1-l0", "Hello PDF", NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f)),
                OcrLine("p1-l1", "Second line", NormalizedBox(0.1f, 0.2f, 0.6f, 0.24f)),
            ),
        )
        val plan = OverlayLayout.plan(page)

        assertFalse(plan.usedFallback)
        assertEquals(2, plan.pieces.size)

        val first = plan.pieces[0]
        assertEquals("Hello PDF", first.text)
        assertEquals(0.1f * 612f, first.left, 0.01f)
        assertEquals(0.5f * 612f, first.right, 0.01f)
        assertEquals((1f - 0.1f) * 792f, first.top, 0.01f)
        assertEquals((1f - 0.14f) * 792f, first.bottom, 0.01f)

        val second = plan.pieces[1]
        assertTrue("Lines should be ordered top to bottom", second.top < first.top)
        assertEquals(0.6f * 612f, second.right, 0.01f)
    }

    @Test
    fun overlayNeverReflowsBrokenOrFlaggedLines() {
        val baseLine = OcrLine("l0", "one", NormalizedBox(0.1f, 0.1f, 0.9f, 0.14f))
        val flagged = PdfPage(1, "/tmp/p.jpg", 1000, 1400, 612f, 792f, listOf(baseLine), layoutFallback = true)
        // The old layout flag no longer changes placement.
        val flaggedPlan = OverlayLayout.plan(flagged)
        assertFalse(flaggedPlan.usedFallback)
        assertEquals(0.1f * 612f, flaggedPlan.pieces.single().left, 0.01f)

        // Newlines inside a line are shown on the line box, not in a new column.
        val newlineInLine = flagged.copy(layoutFallback = false, lines = listOf(baseLine.copy(text = "one\ntwo")))
        val newlinePlan = OverlayLayout.plan(newlineInLine)
        assertFalse(newlinePlan.usedFallback)
        val newlinePiece = newlinePlan.pieces.single()
        assertEquals("one two", newlinePiece.text)
        assertEquals(0.1f * 612f, newlinePiece.left, 0.01f)
        assertEquals(0.9f * 612f, newlinePiece.right, 0.01f)

        // A line with no usable box is left out, never moved to a column.
        val invalidBox = flagged.copy(layoutFallback = false, lines = listOf(baseLine.copy(box = NormalizedBox(0.9f, 0.1f, 0.1f, 0.14f))))
        val invalidPlan = OverlayLayout.plan(invalidBox)
        assertFalse(invalidPlan.usedFallback)
        assertTrue(invalidPlan.pieces.isEmpty())

        // A merged line that owns a tall box keeps that box; no wrapping in a column.
        val giantBox = flagged.copy(
            layoutFallback = false,
            lines = listOf(baseLine.copy(box = NormalizedBox(0.05f, 0.05f, 0.95f, 0.6f))),
        )
        val giantPlan = OverlayLayout.plan(giantBox)
        assertFalse(giantPlan.usedFallback)
        val giantPiece = giantPlan.pieces.single()
        assertEquals("one", giantPiece.text)
        assertEquals(0.05f * 612f, giantPiece.left, 0.01f)
        assertEquals(0.95f * 612f, giantPiece.right, 0.01f)
        assertEquals((1f - 0.05f) * 792f, giantPiece.top, 0.01f)
    }

    @Test
    fun longTextStaysOnItsOwnBoxWithoutWrappingIntoAColumn() {
        val longText = "This is a long cleaned line that is much wider than its box. ".repeat(3).trim()
        val page = PdfPage(
            index = 2,
            imagePath = "/tmp/page_002.jpg",
            widthPx = 1000,
            heightPx = 1400,
            widthPt = 612f,
            heightPt = 792f,
            lines = listOf(
                OcrLine("l0", longText, NormalizedBox(0.10f, 0.20f, 0.60f, 0.23f)),
                OcrLine("l1", "Short line.", NormalizedBox(0.10f, 0.25f, 0.40f, 0.28f)),
            ),
            layoutFallback = true,
        )
        val plan = OverlayLayout.plan(page)

        assertFalse(plan.usedFallback)
        assertEquals(2, plan.pieces.size)
        val first = plan.pieces[0]
        assertEquals(0.10f * 612f, first.left, 0.01f)
        assertEquals(0.60f * 612f, first.right, 0.01f)
        assertEquals((1f - 0.20f) * 792f, first.top, 0.01f)
        assertEquals((1f - 0.23f) * 792f, first.bottom, 0.01f)
        assertEquals(longText, first.text)
        val second = plan.pieces[1]
        assertEquals(0.10f * 612f, second.left, 0.01f)
        assertEquals(0.40f * 612f, second.right, 0.01f)
        assertEquals("Short line.", second.text)
    }

    @Test
    fun overlaySkipsBlankLinesAndHandlesEmptyPages() {
        val page = PdfPage(
            index = 1,
            imagePath = "/tmp/p.jpg",
            widthPx = 100,
            heightPx = 100,
            widthPt = 612f,
            heightPt = 792f,
            lines = listOf(
                OcrLine("l0", "  ", NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f)),
                OcrLine("l1", "Keep", NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f)),
            ),
        )
        val plan = OverlayLayout.plan(page)
        assertFalse(plan.usedFallback)
        assertEquals(listOf("Keep"), plan.pieces.map { it.text })

        val empty = page.copy(lines = emptyList())
        assertTrue(OverlayLayout.plan(empty).pieces.isEmpty())
    }

    @Test
    fun tinyTextIsNormalizedSafelyForZeroDimensions() {
        val box = CoordinateMapper.pixelBoxToNormalized(10, 10, 20, 20, 0, 0)
        assertEquals(NormalizedBox(0f, 0f, 1f, 1f), box)
        assertEquals(1f, CoordinateMapper.bitmapToPdfScale(0, 0, 612f, 792f).first, 0f)
        assertEquals(1f, CoordinateMapper.bitmapToPdfScale(0, 0, 612f, 792f).second, 0f)
    }
}
