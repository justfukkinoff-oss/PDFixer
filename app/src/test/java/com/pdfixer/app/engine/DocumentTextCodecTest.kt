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
    fun addingALineMarksThatPageForFallbackLayout() {
        val pages = listOf(page(1, listOf("1 FIRST", "2 SECOND")))
        val edited = "1 FIRST\n1A NEW LINE\n2 SECOND"

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertTrue(decoded.single().layoutFallback)
        assertEquals(listOf("1 FIRST", "1A NEW LINE", "2 SECOND"), decoded.single().lines.map { it.text })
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
}
