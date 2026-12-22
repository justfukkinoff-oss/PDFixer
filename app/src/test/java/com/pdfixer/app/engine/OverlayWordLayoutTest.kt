package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayWordLayoutTest {

    private fun word(text: String, left: Float, top: Float, right: Float, bottom: Float) =
        OcrWord(text, NormalizedBox(left, top, right, bottom))

    private fun page(vararg lines: OcrLine) = PdfPage(
        index = 1,
        imagePath = "/tmp/page_1.jpg",
        widthPx = 2550,
        heightPx = 3300,
        widthPt = 612f,
        heightPt = 792f,
        lines = lines.toList(),
    )

    @Test
    fun lineNumberAndBodyWordsUseTheirOwnBoxesNotTheMergedLineBox() {
        // A line number at the left and body text far to the right share one
        // line. The merged line box covers the wide gap between them.
        val words = listOf(
            word("5", 0.04f, 0.10f, 0.07f, 0.12f),
            word("intentionally", 0.18f, 0.10f, 0.30f, 0.12f),
            word("touched", 0.32f, 0.10f, 0.40f, 0.12f),
            word("Brianna", 0.60f, 0.10f, 0.70f, 0.12f),
            word("Jackson", 0.72f, 0.10f, 0.80f, 0.12f),
        )
        val line = OcrLine(
            id = "p1-m0",
            text = "5 intentionally touched Brianna Jackson",
            box = NormalizedBox(0.04f, 0.10f, 0.80f, 0.12f),
            words = words,
        )
        val plan = OverlayLayout.plan(page(line))

        assertEquals(false, plan.usedFallback)
        assertEquals(words.size, plan.pieces.size)
        val number = plan.pieces.first { it.text == "5" }
        assertEquals(0.04f * 612f, number.left, 0.01f)
        assertEquals(0.07f * 612f, number.right, 0.01f)
        val name = plan.pieces.first { it.text == "Brianna" }
        assertEquals(0.60f * 612f, name.left, 0.01f)
        assertEquals(0.70f * 612f, name.right, 0.01f)
        assertEquals((1f - 0.12f) * 792f, name.bottom, 0.01f)
        assertEquals((1f - 0.10f) * 792f, name.top, 0.01f)
    }

    @Test
    fun correctedWordWithSameWordCountKeepsItsWordBox() {
        val line = OcrLine(
            id = "p1-m0",
            text = "Brianna Jackson",
            box = NormalizedBox(0.50f, 0.20f, 0.80f, 0.22f),
            words = listOf(
                word("Branna", 0.50f, 0.20f, 0.62f, 0.22f),
                word("Jackson", 0.64f, 0.20f, 0.80f, 0.22f),
            ),
        )
        val plan = OverlayLayout.plan(page(line))

        assertEquals(listOf("Brianna", "Jackson"), plan.pieces.map { it.text })
        assertEquals(0.50f * 612f, plan.pieces[0].left, 0.01f)
        assertEquals(0.62f * 612f, plan.pieces[0].right, 0.01f)
    }

    @Test
    fun changedWordCountFallsBackToTheLineBox() {
        val line = OcrLine(
            id = "p1-m0",
            text = "Brianna Rose Jackson",
            box = NormalizedBox(0.50f, 0.20f, 0.80f, 0.22f),
            words = listOf(word("Brianna", 0.50f, 0.20f, 0.62f, 0.22f)),
        )
        val plan = OverlayLayout.plan(page(line))

        assertEquals(1, plan.pieces.size)
        assertEquals("Brianna Rose Jackson", plan.pieces.single().text)
        assertEquals(0.50f * 612f, plan.pieces.single().left, 0.01f)
        assertEquals(0.80f * 612f, plan.pieces.single().right, 0.01f)
    }

    @Test
    fun invalidWordBoxFallsBackToTheLineBox() {
        val line = OcrLine(
            id = "p1-m0",
            text = "Brianna Jackson",
            box = NormalizedBox(0.50f, 0.20f, 0.80f, 0.22f),
            words = listOf(
                word("Brianna", 0.50f, 0.20f, 0.62f, 0.22f),
                word("Jackson", 0.70f, 0.20f, 0.60f, 0.22f),
            ),
        )
        val plan = OverlayLayout.plan(page(line))

        assertEquals(1, plan.pieces.size)
        assertEquals("Brianna Jackson", plan.pieces.single().text)
    }

    @Test
    fun movingLineBoxMovesWordBoxesWithIt() {
        val oldBox = NormalizedBox(0.04f, 0.10f, 0.80f, 0.12f)
        val newBox = NormalizedBox(0.04f, 0.15f, 0.80f, 0.17f)
        val words = listOf(
            word("5", 0.04f, 0.10f, 0.07f, 0.12f),
            word("Brianna", 0.60f, 0.10f, 0.70f, 0.12f),
        )

        val moved = BoxEditor.transformWords(words, oldBox, newBox)

        assertEquals(2, moved.size)
        assertEquals(0.15f, moved[1].box.top, 0.0001f)
        assertEquals(0.17f, moved[1].box.bottom, 0.0001f)
        assertEquals(0.60f, moved[1].box.left, 0.0001f)
        assertEquals(0.70f, moved[1].box.right, 0.0001f)
    }

    @Test
    fun resizingLineBoxScalesWordBoxesInsideIt() {
        val oldBox = NormalizedBox(0.10f, 0.10f, 0.90f, 0.14f)
        val newBox = NormalizedBox(0.10f, 0.10f, 0.90f, 0.18f)
        val words = listOf(word("Brianna", 0.50f, 0.10f, 0.70f, 0.14f))

        val resized = BoxEditor.transformWords(words, oldBox, newBox)

        assertEquals(1, resized.size)
        assertEquals(0.10f, resized[0].box.top, 0.0001f)
        assertEquals(0.18f, resized[0].box.bottom, 0.0001f)
        assertTrue(resized[0].box.isUsable())
    }
}
