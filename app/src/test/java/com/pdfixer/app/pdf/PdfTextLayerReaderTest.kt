package com.pdfixer.app.pdf

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.engine.OverlayLayout
import com.pdfixer.app.engine.OverlayPiece
import com.pdfixer.app.engine.PdfImagePage
import com.pdfixer.app.engine.SearchablePdfWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class PdfTextLayerReaderTest {

    private val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())

    private fun page(index: Int, widthPt: Float, heightPt: Float, lines: List<OcrLine>) = PdfPage(
        index = index,
        imagePath = "/tmp/$index.jpg",
        widthPx = 1100,
        heightPx = 1400,
        widthPt = widthPt,
        heightPt = heightPt,
        lines = lines,
    )

    private fun export(pages: List<PdfPage>): ByteArray {
        val out = ByteArrayOutputStream()
        SearchablePdfWriter.write(
            out,
            pages.map { page ->
                val plan = OverlayLayout.plan(page)
                PdfImagePage(
                    jpegBytes = fakeJpeg,
                    imageWidthPx = page.widthPx,
                    imageHeightPx = page.heightPx,
                    widthPt = page.widthPt,
                    heightPt = page.heightPt,
                    pieces = plan.pieces,
                )
            },
        )
        return out.toByteArray()
    }

    @Test
    fun readsWordBoxesAndTextBackWithoutOcr() {
        val briannaBox = NormalizedBox(0.20f, 0.10f, 0.32f, 0.13f)
        val lines = listOf(
            OcrLine(
                id = "p1-l0",
                text = "1 Brianna Smith",
                box = NormalizedBox(0.10f, 0.10f, 0.45f, 0.13f),
                words = listOf(
                    OcrWord("1", NormalizedBox(0.10f, 0.10f, 0.12f, 0.13f)),
                    OcrWord("Brianna", briannaBox),
                    OcrWord("Smith", NormalizedBox(0.34f, 0.10f, 0.45f, 0.13f)),
                ),
            ),
            OcrLine(
                id = "p1-l1",
                text = "Second line",
                box = NormalizedBox(0.10f, 0.15f, 0.35f, 0.18f),
                words = listOf(
                    OcrWord("Second", NormalizedBox(0.10f, 0.15f, 0.25f, 0.18f)),
                    OcrWord("line", NormalizedBox(0.27f, 0.15f, 0.35f, 0.18f)),
                ),
            ),
        )
        val pdf = export(listOf(page(1, 612f, 792f, lines)))
        val pdfText = String(pdf, Charsets.ISO_8859_1)
        assertTrue("Word pieces carry a real space for text tools", pdfText.contains("(Brianna ) Tj"))
        assertTrue("Last word on a line needs no extra space", pdfText.contains("(line) Tj"))

        val layer = PdfTextLayerReader.read(pdf)
        assertNotNull(layer)
        assertEquals(1, layer!!.pages.size)
        val extracted = layer.pages[0]
        assertEquals(612f, extracted.widthPt, 0.01f)
        assertEquals(792f, extracted.heightPt, 0.01f)
        assertEquals(2, extracted.lines.size)

        val first = extracted.lines[0]
        assertEquals("1 Brianna Smith", first.text)
        assertEquals(3, first.words.size)
        assertEquals("Brianna", first.words[1].text)
        val box = first.words[1].box
        assertEquals(briannaBox.left, box.left, 0.003f)
        assertEquals(briannaBox.top, box.top, 0.003f)
        assertEquals(briannaBox.right, box.right, 0.003f)
        assertEquals(briannaBox.bottom, box.bottom, 0.003f)

        val second = extracted.lines[1]
        assertEquals("Second line", second.text)
        assertEquals(2, second.words.size)
        assertEquals("line", second.words[1].text)
    }

    @Test
    fun lineWithoutWordBoxesComesBackAsALinePiece() {
        val lines = listOf(
            OcrLine(
                id = "p1-l0",
                text = "Line without word boxes",
                box = NormalizedBox(0.08f, 0.20f, 0.60f, 0.23f),
            ),
        )
        val layer = PdfTextLayerReader.read(export(listOf(page(1, 612f, 792f, lines))))!!
        val line = layer.pages[0].lines.single()
        assertEquals("Line without word boxes", line.text)
        assertTrue(line.words.isEmpty())
        assertEquals(0.08f, line.box.left, 0.004f)
        assertEquals(0.60f, line.box.right, 0.004f)
    }

    @Test
    fun readsSeveralPagesAndKeepsBlankPagesEmpty() {
        val pages = listOf(
            page(
                1,
                612f,
                792f,
                listOf(
                    OcrLine(
                        id = "p1-l0",
                        text = "First page",
                        box = NormalizedBox(0.10f, 0.10f, 0.40f, 0.13f),
                        words = listOf(OcrWord("First", NormalizedBox(0.10f, 0.10f, 0.22f, 0.13f)), OcrWord("page", NormalizedBox(0.24f, 0.10f, 0.40f, 0.13f))),
                    ),
                ),
            ),
            page(2, 612f, 842f, emptyList()),
        )
        val layer = PdfTextLayerReader.read(export(pages))!!
        assertEquals(2, layer.pages.size)
        assertEquals("First page", layer.pages[0].lines.single().text)
        assertTrue(layer.pages[1].lines.isEmpty())
        assertEquals(842f, layer.pages[1].heightPt, 0.01f)
    }

    @Test
    fun readsOlderExportsWhoseWordsHaveNoTrailingSpaces() {
        val out = ByteArrayOutputStream()
        SearchablePdfWriter.write(
            out,
            listOf(
                PdfImagePage(
                    jpegBytes = fakeJpeg,
                    imageWidthPx = 1100,
                    imageHeightPx = 1400,
                    widthPt = 612f,
                    heightPt = 792f,
                    pieces = listOf(
                        OverlayPiece("Hello", 100f, 200f, 150f, 220f),
                        OverlayPiece("World", 170f, 200f, 220f, 220f),
                    ),
                ),
            ),
        )
        val layer = PdfTextLayerReader.read(out.toByteArray())!!
        val line = layer.pages[0].lines.single()
        assertEquals("Hello World", line.text)
        assertEquals(listOf("Hello", "World"), line.words.map { it.text })
    }

    @Test
    fun returnsNullForPdfNotWrittenByPdfixer() {
        val lines = listOf(
            OcrLine(
                id = "p1-l0",
                text = "Some text",
                box = NormalizedBox(0.10f, 0.10f, 0.40f, 0.13f),
                words = listOf(
                    OcrWord("Some", NormalizedBox(0.10f, 0.10f, 0.22f, 0.13f)),
                    OcrWord("text", NormalizedBox(0.24f, 0.10f, 0.40f, 0.13f)),
                ),
            ),
        )
        val pdf = export(listOf(page(1, 612f, 792f, lines)))
        val other = String(pdf, Charsets.ISO_8859_1)
            .replace("PDFixer", "NotPDfx")
            .toByteArray(Charsets.ISO_8859_1)
        assertNull(PdfTextLayerReader.read(other))
    }
}
