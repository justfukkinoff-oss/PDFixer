package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrSegment
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCleanEngineTest {

    private fun word(id: String, text: String, left: Float, top: Float, right: Float, bottom: Float, conf: Float? = 0.98f) =
        OcrWord(id = id, text = text, box = NormalizedBox(left, top, right, bottom), confidence = conf)

    private fun pageWithLines(index: Int, lines: List<OcrLine>) = PdfPage(
        index = index,
        imagePath = "/tmp/page_$index.jpg",
        widthPx = 1000,
        heightPx = 1400,
        widthPt = 612f,
        heightPt = 792f,
        lines = lines,
    )

    @Test
    fun detectsRepeatingHeadersAndFootersWithMaskedDigitsNonDestructively() {
        val pages = (1..5).map { p ->
            val footerText = "Page $p of 5"
            val headerBox = NormalizedBox(0.1f, 0.03f, 0.9f, 0.055f)
            val bodyBox = NormalizedBox(0.1f, 0.40f, 0.9f, 0.43f)
            val footerBox = NormalizedBox(0.35f, 0.94f, 0.65f, 0.965f)
            pageWithLines(
                p,
                listOf(
                    OcrLine("p$p-h", "CONFIDENTIAL REPORT", headerBox),
                    OcrLine("p$p-b", "Unique body paragraph on page $p.", bodyBox),
                    OcrLine("p$p-f", footerText, footerBox),
                ),
            )
        }

        val (flagged, count) = AutoCleanEngine.detectHeadersAndFooters(pages)

        assertEquals(10, count)
        for (page in flagged) {
            assertTrue(page.lines[0].isHeaderFooter)
            assertFalse(page.lines[1].isHeaderFooter)
            assertTrue(page.lines[2].isHeaderFooter)
            // Non-destructive: text and boxes remain untouched.
            assertEquals("CONFIDENTIAL REPORT", page.lines[0].text)
            assertEquals("Page ${page.index} of 5", page.lines[2].text)
            assertEquals(NormalizedBox(0.1f, 0.03f, 0.9f, 0.055f), page.lines[0].box)
        }
    }

    @Test
    fun doesNotFlagHeaderAppearingOnHalfOrFewerPages() {
        val pages = (1..4).map { p ->
            val text = if (p <= 2) "Chapter One" else "Chapter Two"
            pageWithLines(p, listOf(OcrLine("p$p-h", text, NormalizedBox(0.1f, 0.03f, 0.9f, 0.055f))))
        }

        val (result, count) = AutoCleanEngine.detectHeadersAndFooters(pages)
        assertEquals(0, count)
        assertTrue(result.all { page -> page.lines.none { it.isHeaderFooter } })
    }

    @Test
    fun ocrConfusionMatrixAssignsLowCostToClassicOcrSwaps() {
        assertTrue(AutoCleanEngine.ocrWeightedDistance("rn", "m") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("cl", "d") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("vv", "w") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("1", "l") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("0", "O") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("5", "S") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("8", "B") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("modem", "rnodem") < 0.5f)
        assertTrue(AutoCleanEngine.ocrWeightedDistance("cat", "dog") >= 2.0f)
    }

    @Test
    fun consensusSelfCorrectionFixesRareOcrTyposInPlaceAndPreservesCaseAndBoxes() {
        val box1 = NormalizedBox(0.1f, 0.2f, 0.3f, 0.23f)
        val pages = (1..6).map { p ->
            val token = if (p == 6) "CLEVEL4ND" else "CLEVELAND"
            val w = OcrWord("p$p-w0", token, box1, confidence = if (p == 6) 0.55f else 0.99f)
            pageWithLines(
                p,
                listOf(
                    OcrLine(
                        id = "p$p-l0",
                        text = token,
                        box = box1,
                        words = listOf(w),
                        segments = listOf(OcrSegment("p$p-s0", token, box1, listOf(w))),
                    ),
                ),
            )
        }

        val outcome = AutoCleanEngine.applyConsensusCorrection(pages)
        assertEquals(1, outcome.fixedCount)
        val fixedLine = outcome.pages.last().lines.single()
        assertEquals("CLEVELAND", fixedLine.text)
        assertEquals("CLEVELAND", fixedLine.words.single().text)
        assertEquals(box1, fixedLine.words.single().box)
        assertEquals("CLEVELAND", fixedLine.segments.single().text)
    }

    @Test
    fun deterministicTokenPassesFixLigaturesBorderPipesAndNumericSwaps() {
        assertEquals("file", AutoCleanEngine.fixSingleToken("ﬁle").text)
        assertEquals("Hello", AutoCleanEngine.fixSingleToken("|Hello|").text)
        assertEquals("", AutoCleanEngine.fixSingleToken("|").text)
        assertEquals("$100.00", AutoCleanEngine.fixSingleToken("\$1O0.00").text)
        assertEquals("2024", AutoCleanEngine.fixSingleToken("2O24").text)
        assertEquals("01/15/2024", AutoCleanEngine.fixSingleToken("01/l5/2O24").text)
        assertEquals("1,000.00", AutoCleanEngine.fixSingleToken("l,OOO.00").text)
        // Normal English words must not be corrupted into digits.
        assertEquals("SO", AutoCleanEngine.fixSingleToken("SO").text)
        assertEquals("Bill", AutoCleanEngine.fixSingleToken("Bill").text)
        assertEquals("Oil", AutoCleanEngine.fixSingleToken("Oil").text)
    }

    @Test
    fun reviewQueueDeduplicatesSuspectTokensAndBatchReplacesAcrossPages() {
        val box = NormalizedBox(0.1f, 0.2f, 0.3f, 0.23f)
        val pages = listOf(
            pageWithLines(
                1,
                listOf(
                    OcrLine(
                        "p1-l0",
                        "Xyzzy foo",
                        box,
                        words = listOf(
                            word("p1-w0", "Xyzzy", box, conf = 0.40f),
                            word("p1-w1", "foo", box, conf = 0.99f),
                        ),
                    ),
                ),
            ),
            pageWithLines(
                2,
                listOf(
                    OcrLine(
                        "p2-l0",
                        "xyzzy bar",
                        box,
                        words = listOf(
                            word("p2-w0", "xyzzy", box, conf = 0.50f),
                            word("p2-w1", "bar", box, conf = 0.99f),
                        ),
                    ),
                ),
            ),
        )

        val queue = AutoCleanEngine.buildReviewQueue(pages, spellchecker = Spellchecker(setOf("foo", "bar")))
        assertEquals(1, queue.size)
        val item = queue.single()
        assertEquals("xyzzy", item.normalizedToken)
        assertEquals(2, item.count)
        assertEquals(0.45f, item.avgConfidence!!, 0.001f)
        assertEquals(2, item.locations.size)

        val (updated, replaced) = AutoCleanEngine.batchReplaceToken(pages, "xyzzy", "hello")
        assertEquals(2, replaced)
        assertEquals("Hello foo", updated[0].lines[0].text)
        assertEquals("hello bar", updated[1].lines[0].text)
        assertEquals(box, updated[0].lines[0].words[0].box)
    }
}
