package com.pdfixer.app.ocr

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLineMergerTest {

    private fun line(id: String, text: String, left: Float, top: Float, right: Float, bottom: Float, words: List<OcrWord> = emptyList()) =
        OcrLine(id = id, text = text, box = NormalizedBox(left, top, right, bottom), words = words)

    @Test
    fun joinsLineNumberColumnWithBodyTextOnTheSameRowAndPreservesSegments() {
        // Raw ML Kit order: all numbers in a left block first, then all body lines.
        val raw = ArrayList<OcrLine>()
        for (i in 1..25) {
            val top = 0.03f + (i - 1) * 0.035f
            val box = NormalizedBox(0.04f, top, 0.07f, top + 0.025f)
            raw += line("p1-l${raw.size}", i.toString(), box.left, box.top, box.right, box.bottom, listOf(OcrWord("w-num-$i", i.toString(), box, 0.99f)))
        }
        for (i in 1..25) {
            val top = 0.03f + (i - 1) * 0.035f
            val box = NormalizedBox(0.18f, top, 0.80f, top + 0.025f)
            raw += line("p1-l${raw.size}", "BODY LINE $i", box.left, box.top, box.right, box.bottom, listOf(OcrWord("w-body-$i", "BODY", box, 0.95f)))
        }

        val merged = OcrLineMerger.merge(raw, pageIndex = 1)

        assertEquals(25, merged.size)
        assertEquals("1 BODY LINE 1", merged.first().text)
        assertEquals("25 BODY LINE 25", merged.last().text)
        assertTrue(merged.all { it.id.startsWith("p1-m") })
        // Gutter gap is preserved via two separate segment boxes.
        assertEquals(2, merged.first().segments.size)
        assertEquals(0.07f, merged.first().segments[0].box.right, 0.0001f)
        assertEquals(0.18f, merged.first().segments[1].box.left, 0.0001f)
        assertEquals(2, merged.first().words.size)
    }

    @Test
    fun keepsFarApartColumnsSeparateWhenNeitherPartIsALineNumber() {
        val raw = listOf(
            line("a", "Left column text", 0.04f, 0.10f, 0.30f, 0.12f),
            line("b", "Right column text", 0.55f, 0.10f, 0.90f, 0.12f),
        )

        val merged = OcrLineMerger.merge(raw, pageIndex = 1)

        assertEquals(listOf("Left column text", "Right column text"), merged.map { it.text })
    }

    @Test
    fun ordersRowsFromTopToBottomAndJoinsSmallGaps() {
        val raw = listOf(
            line("second-a", "world", 0.20f, 0.20f, 0.35f, 0.22f),
            line("first-b", "more", 0.30f, 0.05f, 0.42f, 0.07f),
            line("second-b", "again", 0.37f, 0.20f, 0.50f, 0.22f),
            line("first-a", "Hello", 0.10f, 0.05f, 0.27f, 0.07f),
        )

        val merged = OcrLineMerger.merge(raw, pageIndex = 2)

        assertEquals(listOf("Hello more", "world again"), merged.map { it.text })
        assertTrue(merged[0].box.top < merged[1].box.top)
        assertEquals(2, merged[0].segments.size)
    }

    @Test
    fun skewedRowFragmentsStillMatchDespiteRunningAverageDrift() {
        val raw = listOf(
            line("a", "1", 0.04f, 0.100f, 0.07f, 0.124f),
            line("b", "slightly", 0.12f, 0.108f, 0.28f, 0.132f),
            line("c", "skewed", 0.30f, 0.114f, 0.48f, 0.138f),
        )

        val merged = OcrLineMerger.merge(raw, pageIndex = 1)

        assertEquals(1, merged.size)
        assertEquals("1 slightly skewed", merged.single().text)
        assertEquals(3, merged.single().segments.size)
    }

    @Test
    fun blankFragmentsAreDropped() {
        val raw = listOf(
            line("a", "1", 0.04f, 0.10f, 0.07f, 0.12f),
            line("b", "   ", 0.18f, 0.10f, 0.30f, 0.12f),
            line("c", "TEXT", 0.20f, 0.10f, 0.40f, 0.12f),
        )

        val merged = OcrLineMerger.merge(raw, pageIndex = 1)

        assertEquals(1, merged.size)
        assertEquals("1 TEXT", merged.single().text)
    }
}
