package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CleanupAction
import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Tests for strict redaction anchoring, rotated boxes, and the box-pile repair. */
class RedactionAnchoringTest {

    private fun rotatedQuad(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        degrees: Float,
    ): NormalizedQuad {
        val radians = Math.toRadians(degrees.toDouble())
        val cos = cos(radians).toFloat()
        val sin = sin(radians).toFloat()
        val ux = cos
        val uy = sin
        val vx = -sin
        val vy = cos
        fun point(along: Float, down: Float) = NormalizedPoint(
            left + ux * width * along + vx * height * down,
            top + uy * width * along + vy * height * down,
        )
        return NormalizedQuad(point(0f, 0f), point(1f, 0f), point(1f, 1f), point(0f, 1f))
    }

    private fun slice(quad: NormalizedQuad, start: Float, end: Float): NormalizedQuad {
        val ux = quad.topRight.x - quad.topLeft.x
        val uy = quad.topRight.y - quad.topLeft.y
        val vx = quad.bottomLeft.x - quad.topLeft.x
        val vy = quad.bottomLeft.y - quad.topLeft.y
        fun point(along: Float, down: Float) = NormalizedPoint(
            quad.topLeft.x + ux * along + vx * down,
            quad.topLeft.y + uy * along + vy * down,
        )
        return NormalizedQuad(point(start, 0f), point(end, 0f), point(end, 1f), point(start, 1f))
    }

    private fun page(
        lines: List<OcrLine>,
        redaction: Boolean = false,
        layoutFallback: Boolean = false,
    ) = PdfPage(
        index = 1,
        imagePath = "/tmp/1.jpg",
        widthPx = 1100,
        heightPx = 1400,
        widthPt = 612f,
        heightPt = 792f,
        lines = lines,
        layoutFallback = layoutFallback,
        isRedactionMode = redaction,
    )

    @Test
    fun strictModeFitsLongerEditedTextInsideTheOriginalTiltedQuad() {
        val quad = rotatedQuad(0.10f, 0.20f, 0.30f, 0.025f, 4f)
        val original = OcrLine(
            id = "l0",
            text = "Total due: \$100",
            box = quad.boundingBox,
            cornerPoints = quad.points(),
        )
        val editedText = "Total amount due after review: \$12,345.67 and costs"
        val editedPage = page(listOf(original.copy(text = editedText)), redaction = true)

        val plan = OverlayLayout.plan(editedPage)
        assertFalse("Redaction mode never uses the column fallback", plan.usedFallback)
        assertEquals(1, plan.pieces.size)
        val piece = plan.pieces.single()
        assertEquals(editedText, piece.text)
        val expectedQuad = CoordinateMapper.normalizedQuadToPdf(quad, 612f, 792f)
        assertEquals(expectedQuad, piece.quad)

        val advance = PdfFontMetrics.measure(editedText, 1f)
        val matrix = CoordinateMapper.textMatrixForPdfQuad(piece.quad!!, advance)!!.matrix
        val boxWidth = hypot(
            expectedQuad.topRight.x - expectedQuad.topLeft.x,
            expectedQuad.topRight.y - expectedQuad.topLeft.y,
        )
        val renderedWidth = advance * hypot(matrix.a, matrix.b)
        assertTrue("Edited text must fit inside the original width", renderedWidth <= boxWidth + 0.05f)
        // The baseline origin does not move, and the tilt is unchanged.
        val expectedTilt = atan2(
            expectedQuad.topRight.y - expectedQuad.topLeft.y,
            expectedQuad.topRight.x - expectedQuad.topLeft.x,
        )
        assertEquals(expectedTilt, atan2(matrix.b, matrix.a), 0.001f)
        val upX = expectedQuad.topLeft.x - expectedQuad.bottomLeft.x
        val upY = expectedQuad.topLeft.y - expectedQuad.bottomLeft.y
        assertEquals(expectedQuad.bottomLeft.x + 0.10f * upX, matrix.e, 0.02f)
        assertEquals(expectedQuad.bottomLeft.y + 0.10f * upY, matrix.f, 0.02f)
    }

    @Test
    fun strictModeKeepsWordAnchorsWhenOneWordIsCorrected() {
        val lineQuad = rotatedQuad(0.10f, 0.30f, 0.50f, 0.022f, 3f)
        val firstQuad = slice(lineQuad, 0f, 0.42f)
        val secondQuad = slice(lineQuad, 0.46f, 1f)
        val line = OcrLine(
            id = "l0",
            text = "Branna Jackson",
            box = lineQuad.boundingBox,
            words = listOf(
                OcrWord("Branna", firstQuad.boundingBox, firstQuad.points()),
                OcrWord("Jackson", secondQuad.boundingBox, secondQuad.points()),
            ),
            cornerPoints = lineQuad.points(),
        )
        val edited = line.copy(text = "Brianna Jackson")
        val plan = OverlayLayout.plan(page(listOf(edited), redaction = true))

        assertFalse(plan.usedFallback)
        assertEquals(listOf("Brianna", "Jackson"), plan.pieces.map { it.text })
        val expectedFirst = CoordinateMapper.normalizedQuadToPdf(firstQuad, 612f, 792f)
        val expectedSecond = CoordinateMapper.normalizedQuadToPdf(secondQuad, 612f, 792f)
        assertEquals(expectedFirst, plan.pieces[0].quad)
        assertEquals(expectedSecond, plan.pieces[1].quad)
        assertTrue(plan.pieces[0].trailingSpace)
        assertFalse(plan.pieces[1].trailingSpace)

        // The corrected word is scaled into its own original word box.
        val advance = PdfFontMetrics.measure("Brianna", 1f)
        val matrix = CoordinateMapper.textMatrixForPdfQuad(plan.pieces[0].quad!!, advance)!!.matrix
        val wordWidth = hypot(
            expectedFirst.topRight.x - expectedFirst.topLeft.x,
            expectedFirst.topRight.y - expectedFirst.topLeft.y,
        )
        assertTrue(advance * hypot(matrix.a, matrix.b) <= wordWidth + 0.05f)
        val expectedTilt = atan2(
            expectedFirst.topRight.y - expectedFirst.topLeft.y,
            expectedFirst.topRight.x - expectedFirst.topLeft.x,
        )
        assertEquals(expectedTilt, atan2(matrix.b, matrix.a), 0.001f)
    }

    @Test
    fun noPageModeFallsBackToAColumn() {
        val line = OcrLine(
            id = "l0",
            text = "one\ntwo",
            box = NormalizedBox(0.10f, 0.20f, 0.40f, 0.23f),
        )
        // Every page is strict now, with or without the old redaction flag.
        for (redaction in listOf(false, true)) {
            val plan = OverlayLayout.plan(page(listOf(line), redaction = redaction))
            assertFalse(plan.usedFallback)
            val piece = plan.pieces.single()
            assertEquals(0.10f * 612f, piece.left, 0.01f)
            assertEquals(0.40f * 612f, piece.right, 0.01f)
            assertEquals("one two", piece.text)
            assertNotNull("Even a box without OCR corners uses the full Tm path", piece.quad)
        }
    }

    @Test
    fun redactionModeDocumentEditKeepsAnchorsWhenLineCountChanges() {
        val quad = rotatedQuad(0.10f, 0.20f, 0.40f, 0.022f, 2f)
        val first = OcrLine("a", "Alpha", quad.boundingBox, cornerPoints = quad.points())
        val second = OcrLine("b", "Beta", NormalizedBox(0.10f, 0.30f, 0.50f, 0.322f))
        val redactionPage = page(listOf(first, second), redaction = true)

        val result = DocumentTextCodec.applyToPages(listOf(redactionPage), "Alpha\nBeta\nGamma").single()
        assertEquals(3, result.lines.size)
        assertEquals(first.box, result.lines[0].box)
        assertEquals(quad, result.lines[0].quad)
        assertEquals(second.box, result.lines[1].box)
        // A line with no OCR word is stacked under the last anchored line, never
        // moved above it or spread over the page.
        val added = result.lines[2]
        assertTrue(added.box.isUsable())
        assertTrue("New line sits under the old anchors", added.box.top >= second.box.bottom - 0.0001f)
        assertNotEquals(first.box, added.box)
        assertFalse(result.layoutFallback)

        // Same line count keeps the original line anchors in place.
        val sameCount = DocumentTextCodec.applyToPages(listOf(redactionPage), "Alpha\nBeta edited").single()
        assertEquals(listOf("Alpha", "Beta edited"), sameCount.lines.map { it.text })
        assertEquals(first.cornerPoints, sameCount.lines[0].cornerPoints)
        assertEquals(second.box, sameCount.lines[1].box)
        assertFalse(sameCount.layoutFallback)

        // Clearing the page never marks it for fallback.
        val cleared = DocumentTextCodec.applyToPages(listOf(redactionPage), "").single()
        assertFalse(cleared.layoutFallback)
        assertTrue(cleared.lines.all { it.text.isBlank() })
        if (cleared.lines.isNotEmpty()) {
            assertEquals(first.box, cleared.lines.single().box)
        }
    }

    @Test
    fun cleanupRemapAndReplaceKeepAnchorsInRedactionMode() {
        val quad = rotatedQuad(0.10f, 0.20f, 0.40f, 0.022f, 2f)
        val old = listOf(
            OcrLine("a", "First", quad.boundingBox, cornerPoints = quad.points()),
            OcrLine("b", "Second", NormalizedBox(0.10f, 0.30f, 0.50f, 0.322f)),
        )

        val strict = CleanupEngine.remapLines(1, old, "First\nSecond\nThird", false, isRedactionMode = true)
        assertEquals(3, strict.first.size)
        assertEquals(old[0].box, strict.first[0].box)
        assertEquals(quad, strict.first[0].quad)
        assertEquals(old[1].box, strict.first[1].box)
        assertTrue("The new line sits under the old anchors", strict.first[2].box.top >= old[1].box.bottom - 0.0001f)
        assertFalse("No remap asks for fallback", strict.second)

        val normal = CleanupEngine.remapLines(1, old, "First\nSecond\nThird", false, isRedactionMode = false)
        assertEquals(strict.first, normal.first)
        assertFalse(normal.second)

        val redactionPage = page(old, redaction = true)
        val replaced = CleanupEngine.replacePageWithLines(redactionPage, listOf("Only one line"))
        assertEquals(1, replaced.lines.size)
        assertEquals("Only one line", replaced.lines[0].text)
        val box = replaced.lines[0].box
        val oldTop = minOf(old[0].box.top, old[1].box.top)
        val oldLeft = minOf(old[0].box.left, old[1].box.left)
        val oldRight = maxOf(old[0].box.right, old[1].box.right)
        assertTrue("Anchor stays on the old text area", box.left >= oldLeft - 0.001f)
        assertTrue(box.right <= oldRight + 0.001f)
        assertTrue(box.top >= oldTop - 0.001f)
        assertTrue(box.bottom <= old[1].box.bottom + 0.001f)
        assertFalse(replaced.layoutFallback)
    }

    @Test
    fun hyphenJoinKeepsTheMergedWordOnTheTwoOldBoxes() {
        val lines = listOf(
            OcrLine("a", "co-", NormalizedBox(0.10f, 0.20f, 0.20f, 0.222f)),
            OcrLine("b", "operate", NormalizedBox(0.10f, 0.24f, 0.30f, 0.262f)),
        )
        for (redaction in listOf(false, true)) {
            val merged = CleanupEngine.applyAction(
                listOf(page(lines, redaction = redaction)),
                CleanupAction.FIX_LINE_BREAK_HYPHENS,
            ).pages.single()
            assertEquals(1, merged.lines.size)
            assertEquals("cooperate", merged.lines[0].text)
            // The joined word spans the two word boxes in the image, not a new column.
            assertEquals(0.10f, merged.lines[0].box.left, 0.001f)
            assertEquals(0.30f, merged.lines[0].box.right, 0.001f)
            assertEquals(0.20f, merged.lines[0].box.top, 0.001f)
            assertEquals(0.262f, merged.lines[0].box.bottom, 0.001f)
        }
    }

    @Test
    fun addedLinesStackUnderTheAnchorsAndNeverPileAboveThem() {
        val old = (0 until 6).map { i ->
            val top = 0.10f + i * 0.05f
            OcrLine("old$i", "Alpha ${('A' + i)}", NormalizedBox(0.10f, top, 0.90f, top + 0.016f))
        }
        val newTexts = listOf("Alpha A", "Zulu Yankee Xray", "Alpha B", "Alpha C", "Alpha D", "Alpha E", "Alpha F")
        val lines = AnchorAligner.applyToLines(old, newTexts, pageIndex = 1, idPrefix = "a")

        assertEquals(newTexts.size, lines.size)
        assertEquals(old[0].box, lines[0].box)
        for (index in 1..5) assertEquals(old[index].box, lines[index + 1].box)
        val added = lines[1]
        assertTrue(added.box.isUsable())
        assertTrue("New line sits under every anchored line", added.box.top >= old.last().box.bottom - 0.0001f)
        assertTrue("No line is placed above the first anchor", lines.all { it.box.top >= old[0].box.top - 0.0001f })
        assertFalse(LineLayout.looksPiled(lines))
    }

    @Test
    fun looksPiledDetectsATopPileAndRepairRestoresTheSpread() {
        val piledLines = (0 until 24).map { i ->
            val top = 0.002f * i
            OcrLine("p$i", "Piled $i", NormalizedBox(0.10f, top, 0.90f, top + 0.018f))
        } + (0 until 3).map { i ->
            val top = 0.12f + i * 0.04f
            OcrLine("ok$i", "Anchor $i", NormalizedBox(0.10f, top, 0.90f, top + 0.018f))
        }
        assertTrue(LineLayout.looksPiled(piledLines))

        val piledPage = page(piledLines)
        val repaired = LineLayout.repairPiledBoxes(piledPage)
        assertFalse(LineLayout.looksPiled(repaired.lines))
        assertEquals(piledLines.map { it.text }, repaired.lines.map { it.text })
        assertTrue(repaired.lines.all { it.box.isUsable() })
        val sorted = repaired.lines.map { it.box.top }.sorted()
        assertEquals(sorted, repaired.lines.map { it.box.top })
        for (index in 0 until repaired.lines.lastIndex) {
            val a = repaired.lines[index].box
            val b = repaired.lines[index + 1].box
            assertTrue("Repaired boxes keep their order and do not overlap", a.bottom <= b.top + 0.001f)
        }

        val normal = page(
            (0 until 10).map { i ->
                val top = 0.10f + i * 0.05f
                OcrLine("n$i", "Line $i", NormalizedBox(0.10f, top, 0.90f, top + 0.018f))
            },
        )
        assertFalse(LineLayout.looksPiled(normal.lines))
        assertEquals(normal, LineLayout.repairPiledBoxes(normal))
    }

    @Test
    fun boxEditorMovesAndResizesRotatedLineKeepingTiltAndWords() {
        val quad = rotatedQuad(0.10f, 0.30f, 0.40f, 0.024f, 5f)
        val wordQuad = slice(quad, 0f, 0.5f)
        val line = OcrLine(
            id = "l0",
            text = "Evidence",
            box = quad.boundingBox,
            words = listOf(OcrWord("Evidence", wordQuad.boundingBox, wordQuad.points())),
            cornerPoints = quad.points(),
        )

        val moved = BoxEditor.moveLine(line, dx = 0.02f, dy = 0.03f)
        assertEquals(5f, moved.rotationDegrees, 0.01f)
        assertEquals(line.box.left + 0.02f, moved.box.left, 0.0003f)
        assertEquals(line.box.top + 0.03f, moved.box.top, 0.0003f)
        assertEquals(line.box.width, moved.box.width, 0.0003f)
        assertEquals(line.box.height, moved.box.height, 0.0003f)
        val movedWord = moved.words.single()
        assertEquals(wordQuad.boundingBox.left + 0.02f, movedWord.box.left, 0.0005f)
        assertEquals(wordQuad.boundingBox.top + 0.03f, movedWord.box.top, 0.0005f)
        assertEquals(5f, movedWord.rotationDegrees, 0.02f)

        val resized = BoxEditor.resizeLine(line, dy = 0.02f)
        assertEquals(5f, resized.rotationDegrees, 0.01f)
        assertEquals(quad.topLeft, resized.quad!!.topLeft)
        assertEquals(quad.topRight, resized.quad!!.topRight)
        assertTrue("Height grows downward", resized.box.bottom > line.box.bottom + 0.01f)
        assertTrue(resized.box.height > line.box.height)
        assertTrue("Words still sit inside the resized line", resized.words.single().box.top >= resized.box.top - 0.0005f)

        // Big drags stay inside the page.
        val clamped = BoxEditor.moveLine(line, dx = 5f, dy = 5f)
        assertTrue(clamped.box.right <= 1.0005f && clamped.box.bottom <= 1.0005f)
        assertEquals(5f, clamped.rotationDegrees, 0.01f)
    }
}
