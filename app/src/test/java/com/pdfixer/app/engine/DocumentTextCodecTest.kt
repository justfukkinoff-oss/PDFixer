package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTextCodecTest {

    private fun page(index: Int, lines: List<String>): PdfPage = PdfPage(
        index = index,
        imagePath = "/tmp/page$index.jpg",
        widthPx = 1000,
        heightPx = 1400,
        widthPt = 612f,
        heightPt = 792f,
        lines = lines.mapIndexed { position, text ->
            OcrLine(
                id = "p$index-l$position",
                text = text,
                box = NormalizedBox(0.1f, 0.1f + position * 0.05f, 0.9f, 0.13f + position * 0.05f),
            )
        },
    )

    @Test
    fun encodeAndDecodeRoundTripKeepsPagesAndBoxes() {
        val pages = listOf(page(1, listOf("1 IN THE DISTRICT COURT", "2 STATE OF OKLAHOMA")), page(2, listOf("3 VOLUME IV", "4 REPORTED BY")))

        val text = DocumentTextCodec.encode(pages)

        assertTrue(text.contains("=== PAGE 2 ==="))
        val decoded = DocumentTextCodec.applyToPages(pages, text)
        assertEquals(pages, decoded)
    }

    @Test
    fun editingTextWithSameLineCountKeepsOcrBoxes() {
        val pages = listOf(page(1, listOf("1 CLEVELANdI222", "2 STATE OF OKLAHO A")))
        val edited = DocumentTextCodec.encode(pages).replace("CLEVELANdI222", "CLEVELAND")

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertFalse(decoded.single().layoutFallback)
        assertEquals(listOf("1 CLEVELAND", "2 STATE OF OKLAHO A"), decoded.single().lines.map { it.text })
        assertEquals(pages.single().lines[0].box, decoded.single().lines[0].box)
    }

    @Test
    fun addingALineKeepsUntouchedBoxesAndInterpolatesInsertedLine() {
        val pages = listOf(page(1, listOf("1 FIRST", "2 SECOND")))
        val edited = "1 FIRST\n1A NEW LINE\n2 SECOND"

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertFalse(decoded.single().layoutFallback)
        val lines = decoded.single().lines
        assertEquals(listOf("1 FIRST", "1A NEW LINE", "2 SECOND"), lines.map { it.text })
        assertEquals(pages.single().lines[0].id, lines[0].id)
        assertEquals(pages.single().lines[0].box, lines[0].box)
        assertEquals(pages.single().lines[1].id, lines[2].id)
        assertEquals(pages.single().lines[1].box, lines[2].box)
        assertTrue(lines[1].box.top > lines[0].box.top && lines[1].box.top < lines[2].box.top)
    }

    @Test
    fun mismatchedPageMarkersDoNotCascadeDriftAcrossPages() {
        val pages = listOf(
            page(1, listOf("P1 A", "P1 B")),
            page(2, listOf("P2 C", "P2 D")),
            page(3, listOf("P3 E", "P3 F")),
        )
        // Page 2 marker is missing/deleted, leaving Page 3 marker intact.
        val edited = "P1 A fixed\n=== PAGE 3 ===\nP3 E fixed\nP3 F"

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        // Page 3 keeps its own edited lines cleanly without cross-page slicing.
        assertEquals(listOf("P3 E fixed", "P3 F"), decoded[2].lines.map { it.text })
        // Page 2 was unmatched by marker so it stays untouched rather than shifting.
        assertEquals(listOf("P2 C", "P2 D"), decoded[1].lines.map { it.text })
    }

    @Test
    fun removingAllMarkersDistributesLinesByOriginalPageCounts() {
        val pages = listOf(page(1, listOf("1 A", "2 B")), page(2, listOf("3 C", "4 D")))
        val edited = "1 A fixed\n2 B fixed\n3 C fixed\n4 D fixed"

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertEquals(listOf("1 A fixed", "2 B fixed"), decoded[0].lines.map { it.text })
        assertEquals(listOf("3 C fixed", "4 D fixed"), decoded[1].lines.map { it.text })
    }

    @Test
    fun splitIntoAiChunksKeepsEveryChunkSmallAndKeepsLines() {
        val text = (1..40).joinToString("\n") { "Line $it with some words to fill the chunk" }
        val chunks = DocumentTextCodec.splitIntoAiChunks(text, maxChars = 120)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 120 })
        assertEquals(text, chunks.joinToString("\n"))
    }

    @Test
    fun largeTextFitsInOneChunkForBigContextModels() {
        val text = (1..2000).joinToString("\n") { "Line $it with enough words to make a realistic OCR line." }
        val chunks = DocumentTextCodec.splitIntoAiChunks(text, maxChars = 200_000)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks.single())
    }

    @Test
    fun splitForRetryPrefersPageBoundariesAndKeepsAllText() {
        val page1 = (1..30).joinToString("\n") { "Page one line $it with some words" }
        val page2 = (1..30).joinToString("\n") { "Page two line $it with some words" }
        val text = page1 + "\n" + DocumentTextCodec.marker(2) + "\n" + page2

        val halves = DocumentTextCodec.splitForRetry(text, minChars = 50)
        assertTrue(halves != null)
        assertEquals(text, halves!!.first + "\n" + halves.second)
        assertTrue(halves.second.startsWith(DocumentTextCodec.marker(2)))
        assertTrue(DocumentTextCodec.keepsPageMarkers(text, halves.first + "\n" + halves.second))
        assertEquals(null, DocumentTextCodec.splitForRetry("too short", minChars = 50))
    }

    @Test
    fun keepsPageMarkersRejectsDroppedOrAddedMarkers() {
        val before = "one\n=== PAGE 2 ===\ntwo\n=== PAGE 3 ===\nthree"
        assertTrue(DocumentTextCodec.keepsPageMarkers(before, "ONE\n=== page 2 ===\nTWO\n=== PAGE 3 ===\nTHREE"))
        assertFalse(DocumentTextCodec.keepsPageMarkers(before, "one\ntwo\n=== PAGE 3 ===\nthree"))
        assertFalse(DocumentTextCodec.keepsPageMarkers(before, "one\n=== PAGE 2 ===\ntwo\n=== PAGE 3 ===\nthree\n=== PAGE 4 ==="))
        assertTrue(DocumentTextCodec.keepsPageMarkers("single page", "single fixed page"))
    }
}
