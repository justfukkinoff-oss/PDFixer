package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PdfQuad
import com.pdfixer.app.domain.model.RuleRecipe
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every edit keeps each word on its own scan box. No edit moves a box to a new
 * layout, and a line count change never makes text jump above or below the scan.
 */
class WordAnchorTest {

    private val width = 612f
    private val height = 792f

    private fun w(text: String, left: Float, top: Float, right: Float, bottom: Float): OcrWord =
        OcrWord(text = text, box = NormalizedBox(left, top, right, bottom))

    private fun row(id: String, top: Float, vararg words: OcrWord): OcrLine {
        val box = NormalizedBox(
            left = words.minOf { it.box.left },
            top = top,
            right = words.maxOf { it.box.right },
            bottom = words.maxOf { it.box.bottom },
        )
        return OcrLine(id = id, text = words.joinToString(" ") { it.text }, box = box, words = words.toList())
    }

    private fun transcriptPage(): PdfPage {
        val line1 = row(
            "p1-l0",
            0.10f,
            w("1.", 0.08f, 0.10f, 0.11f, 0.13f),
            w("There", 0.13f, 0.10f, 0.23f, 0.13f),
            w("was", 0.24f, 0.10f, 0.30f, 0.13f),
            w("insufficient", 0.31f, 0.10f, 0.50f, 0.13f),
            w("evidence", 0.51f, 0.10f, 0.65f, 0.13f),
        )
        val line2 = row(
            "p1-l1",
            0.14f,
            w("guilty", 0.08f, 0.14f, 0.18f, 0.17f),
            w("of", 0.19f, 0.14f, 0.23f, 0.17f),
            w("two", 0.24f, 0.14f, 0.31f, 0.17f),
            w("counts", 0.32f, 0.14f, 0.43f, 0.17f),
        )
        val line3 = row(
            "p1-l2",
            0.18f,
            w("Brianna", 0.08f, 0.18f, 0.20f, 0.21f),
            w("Jackson", 0.21f, 0.18f, 0.33f, 0.21f),
        )
        return PdfPage(1, "/tmp/p.jpg", 1000, 1400, width, height, listOf(line1, line2, line3))
    }

    private fun assertBox(expected: NormalizedBox, actual: NormalizedBox, tol: Float = 0.001f) {
        assertEquals("left", expected.left, actual.left, tol)
        assertEquals("top", expected.top, actual.top, tol)
        assertEquals("right", expected.right, actual.right, tol)
        assertEquals("bottom", expected.bottom, actual.bottom, tol)
    }

    private fun assertPdfQuad(expected: PdfQuad, actual: PdfQuad?, tol: Float = 0.05f) {
        assertNotNull("Expected a rotated quad anchor", actual)
        assertEquals("topLeft x", expected.topLeft.x, actual!!.topLeft.x, tol)
        assertEquals("topLeft y", expected.topLeft.y, actual.topLeft.y, tol)
        assertEquals("topRight x", expected.topRight.x, actual.topRight.x, tol)
        assertEquals("topRight y", expected.topRight.y, actual.topRight.y, tol)
        assertEquals("bottomRight x", expected.bottomRight.x, actual.bottomRight.x, tol)
        assertEquals("bottomRight y", expected.bottomRight.y, actual.bottomRight.y, tol)
        assertEquals("bottomLeft x", expected.bottomLeft.x, actual.bottomLeft.x, tol)
        assertEquals("bottomLeft y", expected.bottomLeft.y, actual.bottomLeft.y, tol)
    }

    private fun assertAnchoredToBoxes(line: OcrLine, expected: List<OcrWord>) {
        assertEquals(expected.map { it.text }, line.words.map { it.text })
        expected.forEachIndexed { index, word -> assertBox(word.box, line.words[index].box) }
    }

    @Test
    fun correctedOcrWordKeepsItsOwnWordBoxAndNeighboursStayExact() {
        val original = transcriptPage()
        val edited = "1. There was sufficient evidence\nguilty of two counts\nBrianna Jackson"
        val page = DocumentTextCodec.applyToPages(listOf(original), edited).single()

        assertFalse(page.layoutFallback)
        assertEquals(3, page.lines.size)
        val words0 = page.lines[0].words
        assertEquals(listOf("1.", "There", "was", "sufficient", "evidence"), words0.map { it.text })
        assertBox(original.lines[0].words[0].box, words0[0].box)
        assertBox(original.lines[0].words[1].box, words0[1].box)
        assertBox(original.lines[0].words[2].box, words0[2].box)
        // "sufficient" replaced the OCR word "insufficient" and sits on its box.
        assertBox(original.lines[0].words[3].box, words0[3].box)
        assertBox(original.lines[0].words[4].box, words0[4].box)
        // Unchanged lines keep their exact word boxes.
        assertAnchoredToBoxes(page.lines[1], original.lines[1].words)
        assertAnchoredToBoxes(page.lines[2], original.lines[2].words)

        val plan = OverlayLayout.plan(page)
        assertFalse(plan.usedFallback)
        assertEquals(11, plan.pieces.size)
        val originalWords = original.lines.flatMap { it.words }
        originalWords.forEachIndexed { index, word ->
            val piece = plan.pieces[index]
            val rect = CoordinateMapper.normalizedBoxToPdfRect(word.box, width, height)
            assertEquals(if (index == 3) "sufficient" else word.text, piece.text)
            assertEquals(rect.left, piece.left, 0.05f)
            assertEquals(rect.right, piece.right, 0.05f)
            assertEquals(rect.top, piece.top, 0.05f)
            assertEquals(rect.bottom, piece.bottom, 0.05f)
        }
    }

    @Test
    fun rewrittenGarbageWithFewerLinesKeepsEveryWordOnAnOldWordBox() {
        val old = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(
                row(
                    "l0",
                    0.10f,
                    w("xx", 0.08f, 0.10f, 0.15f, 0.13f),
                    w("yy", 0.16f, 0.10f, 0.24f, 0.13f),
                    w("zz", 0.25f, 0.10f, 0.31f, 0.13f),
                    w("ww", 0.32f, 0.10f, 0.41f, 0.13f),
                ),
                row(
                    "l1",
                    0.14f,
                    w("aa", 0.08f, 0.14f, 0.17f, 0.17f),
                    w("bb", 0.18f, 0.14f, 0.27f, 0.17f),
                    w("cc", 0.28f, 0.14f, 0.37f, 0.17f),
                ),
                row(
                    "l2",
                    0.18f,
                    w("dd", 0.08f, 0.18f, 0.19f, 0.21f),
                    w("ee", 0.20f, 0.18f, 0.33f, 0.21f),
                ),
            ),
        )
        val edited = "Corrected first line here\nguilty of two counts and more"
        val page = DocumentTextCodec.applyToPages(listOf(old), edited).single()

        assertFalse(page.layoutFallback)
        assertEquals(2, page.lines.size)
        // The garbage OCR had 9 words in 3 lines; the clean text has 10 words in 2 lines.
        // Every new word sits on an old OCR word box; none moved to a margin.
        val oldBoxes = old.lines.flatMap { it.words }.map { it.box }
        assertEquals(4, page.lines[0].words.size)
        assertEquals(6, page.lines[1].words.size)
        for (word in page.lines.flatMap { it.words }) {
            assertTrue(
                "Word ${word.text} is not on an OCR word box",
                oldBoxes.any { box ->
                    abs(box.left - word.box.left) < 0.001f &&
                        abs(box.top - word.box.top) < 0.001f &&
                        abs(box.right - word.box.right) < 0.001f &&
                        abs(box.bottom - word.box.bottom) < 0.001f
                },
            )
        }
        val plan = OverlayLayout.plan(page)
        assertFalse(plan.usedFallback)
        val left = 0.08f * width - 0.5f
        val right = 0.43f * width + 0.5f
        val top = (1f - 0.10f) * height + 0.5f
        val bottom = (1f - 0.21f) * height - 0.5f
        for (piece in plan.pieces) {
            assertTrue("Piece moved left of the OCR column", piece.left >= left)
            assertTrue("Piece moved right of the OCR column", piece.right <= right)
            assertTrue("Piece moved above the OCR lines", piece.top <= top)
            assertTrue("Piece moved below the OCR lines", piece.bottom >= bottom)
        }
    }

    @Test
    fun splittingOneOcrLineIntoTwoLinesKeepsAllWordBoxes() {
        val original = transcriptPage()
        val edited = "1. There was insufficient evidence\nguilty of\ntwo counts\nBrianna Jackson"
        val page = DocumentTextCodec.applyToPages(listOf(original), edited).single()

        assertFalse(page.layoutFallback)
        assertEquals(4, page.lines.size)
        assertAnchoredToBoxes(page.lines[0], original.lines[0].words)
        assertEquals(listOf("guilty", "of"), page.lines[1].words.map { it.text })
        assertBox(original.lines[1].words[0].box, page.lines[1].words[0].box)
        assertBox(original.lines[1].words[1].box, page.lines[1].words[1].box)
        assertEquals(listOf("two", "counts"), page.lines[2].words.map { it.text })
        assertBox(original.lines[1].words[2].box, page.lines[2].words[0].box)
        assertBox(original.lines[1].words[3].box, page.lines[2].words[1].box)
        assertAnchoredToBoxes(page.lines[3], original.lines[2].words)
    }

    @Test
    fun splitWordDividesItsOwnBoxAndKeepsNeighboursExact() {
        val brianna = w("Brianna", 0.50f, 0.20f, 0.70f, 0.23f)
        val jackson = w("Jackson", 0.72f, 0.20f, 0.90f, 0.23f)
        val page = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(row("l0", 0.20f, brianna, jackson)),
        )
        val result = DocumentTextCodec.applyToPages(listOf(page), "Bri anna Jackson").single()
        val line = result.lines.single()

        assertEquals(listOf("Bri", "anna", "Jackson"), line.words.map { it.text })
        val bri = line.words[0].box
        val anna = line.words[1].box
        val jack = line.words[2].box
        assertEquals(0.50f, bri.left, 0.002f)
        assertEquals(0.70f, anna.right, 0.002f)
        assertEquals(0.20f, bri.top, 0.001f)
        assertEquals(0.23f, anna.bottom, 0.001f)
        // The two parts touch and share the old word box, 3/7 and 4/7 wide.
        assertEquals(bri.right, anna.left, 0.001f)
        assertEquals(0.50f + 0.20f * 3f / 7f, bri.right, 0.003f)
        assertBox(jackson.box, jack)

        val plan = OverlayLayout.plan(result)
        assertEquals(3, plan.pieces.size)
        assertEquals(0.50f * width, plan.pieces[0].left, 0.05f)
        assertEquals(plan.pieces[0].right, plan.pieces[1].left, 0.05f)
        assertEquals(0.70f * width, plan.pieces[1].right, 0.05f)
        assertEquals(0.72f * width, plan.pieces[2].left, 0.05f)
        assertEquals(0.90f * width, plan.pieces[2].right, 0.05f)
    }

    @Test
    fun joinedWordsGetTheUnionOfTheirOwnBoxesAndNeighboursStayExact() {
        val bri = w("Bri", 0.50f, 0.20f, 0.56f, 0.23f)
        val anna = w("anna", 0.57f, 0.20f, 0.70f, 0.23f)
        val jackson = w("Jackson", 0.72f, 0.20f, 0.90f, 0.23f)
        val page = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(row("l0", 0.20f, bri, anna, jackson)),
        )
        val result = DocumentTextCodec.applyToPages(listOf(page), "Brianna Jackson").single()
        val line = result.lines.single()

        assertEquals(listOf("Brianna", "Jackson"), line.words.map { it.text })
        assertEquals(0.50f, line.words[0].box.left, 0.002f)
        assertEquals(0.70f, line.words[0].box.right, 0.002f)
        assertEquals(0.20f, line.words[0].box.top, 0.001f)
        assertEquals(0.23f, line.words[0].box.bottom, 0.001f)
        assertBox(jackson.box, line.words[1].box)

        val plan = OverlayLayout.plan(result)
        assertEquals(2, plan.pieces.size)
        assertEquals("Brianna", plan.pieces[0].text)
        assertEquals(0.50f * width, plan.pieces[0].left, 0.05f)
        assertEquals(0.70f * width, plan.pieces[0].right, 0.05f)
        assertEquals("Jackson", plan.pieces[1].text)
        assertEquals(0.72f * width, plan.pieces[1].left, 0.05f)
    }

    @Test
    fun insertedWordTakesTheFreeGapAndExistingWordsKeepTheirBoxes() {
        val brianna = w("Brianna", 0.50f, 0.20f, 0.62f, 0.23f)
        val jackson = w("Jackson", 0.64f, 0.20f, 0.80f, 0.23f)
        val page = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(row("l0", 0.20f, brianna, jackson)),
        )
        val result = DocumentTextCodec.applyToPages(listOf(page), "Brianna Rose Jackson").single()
        val line = result.lines.single()

        assertEquals(listOf("Brianna", "Rose", "Jackson"), line.words.map { it.text })
        assertBox(brianna.box, line.words[0].box)
        assertBox(jackson.box, line.words[2].box)
        val rose = line.words[1].box
        assertEquals(0.62f, rose.left, 0.002f)
        assertEquals(0.64f, rose.right, 0.002f)
        assertEquals(0.20f, rose.top, 0.001f)
        assertEquals(0.23f, rose.bottom, 0.001f)

        val plan = OverlayLayout.plan(result)
        val briRect = CoordinateMapper.normalizedBoxToPdfRect(brianna.box, width, height)
        val jackRect = CoordinateMapper.normalizedBoxToPdfRect(jackson.box, width, height)
        assertEquals("Brianna", plan.pieces[0].text)
        assertEquals(briRect.left, plan.pieces[0].left, 0.05f)
        assertEquals(briRect.right, plan.pieces[0].right, 0.05f)
        assertEquals("Jackson", plan.pieces[2].text)
        assertEquals(jackRect.left, plan.pieces[2].left, 0.05f)
        assertEquals(jackRect.right, plan.pieces[2].right, 0.05f)
        assertEquals("Rose", plan.pieces[1].text)
        assertTrue(plan.pieces[1].left >= briRect.right - 0.05f)
        assertTrue(plan.pieces[1].right <= jackRect.left + 0.05f)
    }

    @Test
    fun deletingAWordLeavesTheOtherWordBoxesExact() {
        val brianna = w("Brianna", 0.50f, 0.20f, 0.62f, 0.23f)
        val rose = w("Rose", 0.64f, 0.20f, 0.72f, 0.23f)
        val jackson = w("Jackson", 0.74f, 0.20f, 0.90f, 0.23f)
        val page = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(row("l0", 0.20f, brianna, rose, jackson)),
        )
        val result = DocumentTextCodec.applyToPages(listOf(page), "Brianna Jackson").single()
        val line = result.lines.single()

        assertEquals(listOf("Brianna", "Jackson"), line.words.map { it.text })
        assertBox(brianna.box, line.words[0].box)
        assertBox(jackson.box, line.words[1].box)
        val plan = OverlayLayout.plan(result)
        assertEquals(2, plan.pieces.size)
        assertEquals(0.50f * width, plan.pieces[0].left, 0.05f)
        assertEquals(0.74f * width, plan.pieces[1].left, 0.05f)
        assertFalse(plan.usedFallback)
    }

    @Test
    fun repeatedTypingNeverMovesTheWordBoxes() {
        val brianna = w("Branna", 0.50f, 0.20f, 0.62f, 0.23f)
        val jackson = w("Jackson", 0.64f, 0.20f, 0.80f, 0.23f)
        val original = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(row("l0", 0.20f, brianna, jackson)),
        )
        var pages = listOf(original)
        for (text in listOf("Brianna Jackson", "Brianna Jackson", "Brianna Smith", "Brianna Smith")) {
            pages = DocumentTextCodec.applyToPages(pages, text)
            val line = pages.single().lines.single()
            assertEquals(listOf("Brianna", text.substringAfter(' ')), line.words.take(2).map { it.text })
            assertBox(brianna.box, line.words[0].box)
            assertBox(jackson.box, line.words[1].box)
            assertFalse(pages.single().layoutFallback)
        }
        // Re-applying the same text is a no-op that keeps the pages equal.
        val unchanged = DocumentTextCodec.applyToPages(pages, "Brianna Smith")
        assertEquals(pages, unchanged)
    }

    @Test
    fun rotatedWordQuadsKeepTheirTiltOnEditAndSplit() {
        val lineQuad = rotatedQuad(0.20f, 0.30f, 0.40f, 0.03f, 4f)
        val totalQuad = sliceQuad(lineQuad, 0f, 0.45f)
        val dueQuad = sliceQuad(lineQuad, 0.50f, 1f)
        val total = OcrWord("Total", totalQuad.boundingBox, totalQuad.points())
        val due = OcrWord("due", dueQuad.boundingBox, dueQuad.points())
        val line = OcrLine(
            id = "l0",
            text = "Total due",
            box = lineQuad.boundingBox,
            words = listOf(total, due),
            cornerPoints = lineQuad.points(),
        )
        val page = PdfPage(1, "/tmp/p.jpg", 1000, 1400, width, height, listOf(line))

        // One word corrected: every word keeps its rotated quad.
        val edited = DocumentTextCodec.applyToPages(listOf(page), "Total paid").single()
        val editedLine = edited.lines.single()
        assertEquals(listOf("Total", "paid"), editedLine.words.map { it.text })
        assertBox(total.box, editedLine.words[0].box)
        assertBox(due.box, editedLine.words[1].box)
        assertEquals(4f, editedLine.words[1].rotationDegrees, 0.25f)
        val editedPlan = OverlayLayout.plan(edited)
        assertEquals(2, editedPlan.pieces.size)
        assertPdfQuad(
            CoordinateMapper.normalizedQuadToPdf(totalQuad, width, height),
            editedPlan.pieces[0].quad,
        )
        assertPdfQuad(
            CoordinateMapper.normalizedQuadToPdf(dueQuad, width, height),
            editedPlan.pieces[1].quad,
        )

        // One rotated word split in two: both parts stay on the tilted word quad.
        val split = DocumentTextCodec.applyToPages(listOf(page), "To tal due").single()
        val splitLine = split.lines.single()
        assertEquals(listOf("To", "tal", "due"), splitLine.words.map { it.text })
        assertEquals(4f, splitLine.words[0].rotationDegrees, 0.25f)
        assertEquals(4f, splitLine.words[1].rotationDegrees, 0.25f)
        assertBox(due.box, splitLine.words[2].box)
        val splitPlan = OverlayLayout.plan(split)
        assertEquals(3, splitPlan.pieces.size)
        assertNotNull(splitPlan.pieces[0].quad)
        assertNotNull(splitPlan.pieces[1].quad)
        val firstQuad = splitPlan.pieces[0].quad!!
        val secondQuad = splitPlan.pieces[1].quad!!
        // The sliced pieces stay inside the old word; the neighbour keeps its exact quad.
        assertPdfQuad(CoordinateMapper.normalizedQuadToPdf(dueQuad, width, height), splitPlan.pieces[2].quad)
        val oldPdf = CoordinateMapper.normalizedQuadToPdf(totalQuad, width, height)
        assertTrue(firstQuad.topLeft.x >= oldPdf.topLeft.x - 0.05f)
        assertTrue(secondQuad.topRight.x <= oldPdf.topRight.x + 0.05f)
        // The sliced piece keeps the same physical tilt as the old rotated word.
        val oldAngle = Math.toDegrees(
            atan2(oldPdf.topRight.y - oldPdf.topLeft.y, oldPdf.topRight.x - oldPdf.topLeft.x).toDouble(),
        ).toFloat()
        val pieceAngle = Math.toDegrees(
            atan2(firstQuad.topRight.y - firstQuad.topLeft.y, firstQuad.topRight.x - firstQuad.topLeft.x).toDouble(),
        ).toFloat()
        assertEquals(oldAngle, pieceAngle, 0.05f)
    }

    @Test
    fun newTextNotInScanIsStackedUnderAllAnchorsAndMovesNothing() {
        val original = transcriptPage()
        val edited = "1. There was insufficient evidence\nNEW TEXT NOT IN SCAN\nguilty of two counts\nBrianna Jackson"
        val page = DocumentTextCodec.applyToPages(listOf(original), edited).single()

        assertFalse(page.layoutFallback)
        assertEquals(4, page.lines.size)
        assertAnchoredToBoxes(page.lines[0], original.lines[0].words)
        assertAnchoredToBoxes(page.lines[2], original.lines[1].words)
        assertAnchoredToBoxes(page.lines[3], original.lines[2].words)
        val added = page.lines[1]
        assertEquals("NEW TEXT NOT IN SCAN", added.text)
        assertTrue("New text line needs a usable box", added.box.isUsable())
        assertTrue("Only new text goes under the scan words", added.box.top >= original.lines[2].box.bottom - 0.001f)
        assertTrue(added.words.isEmpty())

        val plan = OverlayLayout.plan(page)
        assertFalse(plan.usedFallback)
        val oldWords = original.lines.flatMap { it.words }
        // Pieces: line 1 words (5), the new line piece, line 2 words (4), line 3 words (2).
        assertEquals(12, plan.pieces.size)
        val oldPieces = plan.pieces.take(5) + plan.pieces.drop(6)
        oldWords.forEachIndexed { index, word ->
            val rect = CoordinateMapper.normalizedBoxToPdfRect(word.box, width, height)
            assertEquals(word.text, oldPieces[index].text)
            assertEquals(rect.left, oldPieces[index].left, 0.05f)
            assertEquals(rect.right, oldPieces[index].right, 0.05f)
            assertEquals(rect.top, oldPieces[index].top, 0.05f)
            assertEquals(rect.bottom, oldPieces[index].bottom, 0.05f)
        }
        val addedPiece = plan.pieces[5]
        assertEquals("NEW TEXT NOT IN SCAN", addedPiece.text)
        assertTrue(addedPiece.top <= (1f - original.lines[2].box.bottom) * height + 0.5f)
    }

    @Test
    fun lineWithoutWordBoxesKeepsItsLineBoxAndInventsNoWordBoxes() {
        val line = OcrLine("l0", "HEADER", NormalizedBox(0.10f, 0.10f, 0.40f, 0.14f))
        val page = PdfPage(1, "/tmp/p.jpg", 1000, 1400, width, height, listOf(line))
        val result = DocumentTextCodec.applyToPages(listOf(page), "HEADING").single()
        val edited = result.lines.single()

        assertEquals("HEADING", edited.text)
        assertEquals(line.box, edited.box)
        assertTrue("No word boxes are invented for a line-level anchor", edited.words.isEmpty())
        val plan = OverlayLayout.plan(result)
        val piece = plan.pieces.single()
        assertEquals("HEADING", piece.text)
        assertEquals(0.10f * width, piece.left, 0.05f)
        assertEquals(0.40f * width, piece.right, 0.05f)
    }

    @Test
    fun cleanupRuleAndFindReplaceKeepWordBoxes() {
        val one = w("teh", 0.10f, 0.10f, 0.20f, 0.13f)
        val two = w("cat", 0.22f, 0.10f, 0.40f, 0.13f)
        val page = PdfPage(
            1,
            "/tmp/p.jpg",
            1000,
            1400,
            width,
            height,
            listOf(row("l0", 0.10f, one, two)),
        )
        val recipe = RuleRecipe(title = "Fix typo", find = "teh", replacement = "the")
        val cleaned = CleanupEngine.applyRecipes(listOf(page), listOf(recipe)).pages.single()
        val cleanedLine = cleaned.lines.single()
        assertEquals("the cat", cleanedLine.text)
        assertBox(one.box, cleanedLine.words[0].box)
        assertBox(two.box, cleanedLine.words[1].box)
        assertFalse(cleaned.layoutFallback)

        val options = FindOptions(find = "cat", replaceWith = "dog")
        val outcome = FindReplaceEngine.replaceInPages(listOf(page), options)
        val replacedLine = outcome.pages[0].lines.single()
        assertEquals("teh dog", replacedLine.text)
        assertBox(one.box, replacedLine.words[0].box)
        assertBox(two.box, replacedLine.words[1].box)
        assertFalse(outcome.pages[0].layoutFallback)
    }

    // ------------------------------------------------------------------
    // Rotated quad helpers
    // ------------------------------------------------------------------

    private fun rotatedQuad(cx: Float, cy: Float, w: Float, h: Float, degrees: Float): NormalizedQuad {
        val radians = Math.toRadians(degrees.toDouble()).toFloat()
        val cosA = cos(radians)
        val sinA = sin(radians)
        fun rotate(x: Float, y: Float): NormalizedPoint {
            val dx = x * cosA - y * sinA
            val dy = x * sinA + y * cosA
            return NormalizedPoint(cx + dx, cy + dy)
        }
        val hw = w / 2f
        val hh = h / 2f
        return NormalizedQuad(
            topLeft = rotate(-hw, -hh),
            topRight = rotate(hw, -hh),
            bottomRight = rotate(hw, hh),
            bottomLeft = rotate(-hw, hh),
        )
    }

    private fun sliceQuad(quad: NormalizedQuad, start: Float, end: Float): NormalizedQuad {
        fun along(fraction: Float, top: Boolean): NormalizedPoint {
            val a = if (top) quad.topLeft else quad.bottomLeft
            val b = if (top) quad.topRight else quad.bottomRight
            return NormalizedPoint(a.x + (b.x - a.x) * fraction, a.y + (b.y - a.y) * fraction)
        }
        return NormalizedQuad(
            topLeft = along(start, true),
            topRight = along(end, true),
            bottomRight = along(end, false),
            bottomLeft = along(start, false),
        )
    }

}
