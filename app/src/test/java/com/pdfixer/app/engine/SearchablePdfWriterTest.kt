package com.pdfixer.app.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SearchablePdfWriterTest {

    private val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0xFF.toByte(), 0xD9.toByte())

    private fun imagePage(
        widthPt: Float = 612f,
        heightPt: Float = 792f,
        pieces: List<OverlayPiece>,
    ) = PdfImagePage(
        jpegBytes = fakeJpeg,
        imageWidthPx = 2550,
        imageHeightPx = 3300,
        widthPt = widthPt,
        heightPt = heightPt,
        pieces = pieces,
    )

    @Test
    fun writesTwoPagesWithInvisibleTextLayerAndValidXref() {
        val pages = listOf(
            imagePage(
                pieces = listOf(
                    OverlayPiece("Hello (PDF)", 61.2f, 680f, 300f, 700f),
                    OverlayPiece("Search me", 61.2f, 640f, 300f, 660f),
                ),
            ),
            imagePage(
                heightPt = 842f,
                pieces = listOf(OverlayPiece("Second page", 50f, 700f, 300f, 720f)),
            ),
        )
        val out = ByteArrayOutputStream()
        SearchablePdfWriter.write(out, pages, title = "Test Title")
        val pdf = out.toByteArray()
        val text = String(pdf, Charsets.ISO_8859_1)

        assertTrue(text.startsWith("%PDF-1.4\n"))
        assertTrue(text.trimEnd().endsWith("%%EOF"))
        assertTrue(text.contains("/Type /Catalog"))
        assertTrue(text.contains("/Type /Pages /Kids [5 0 R 8 0 R] /Count 2"))
        assertTrue(text.contains("/BaseFont /Helvetica /Encoding /WinAnsiEncoding"))
        assertTrue(text.contains("/Title (Test Title)"))
        assertEquals(2, Regex("/Subtype /Image").findAll(text).count())
        assertEquals(2, Regex("/Filter /DCTDecode").findAll(text).count())
        assertEquals(1, Regex("/MediaBox \\[0 0 612 792\\]").findAll(text).count())
        assertEquals(1, Regex("/MediaBox \\[0 0 612 842\\]").findAll(text).count())
        assertEquals(2, Regex("/Im0 Do").findAll(text).count())
        assertEquals(2, Regex("\n3 Tr\n").findAll(text).count())
        assertTrue(text.contains("(Hello \\(PDF\\)) Tj"))
        assertTrue(text.contains("(Search me) Tj"))
        assertTrue(text.contains("(Second page) Tj"))

        val startXref = Regex("startxref\n(\\d+)\n%%EOF").find(text)!!.groupValues[1].toInt()
        val xrefLines = text.substring(startXref).split("\n")
        assertEquals("xref", xrefLines[0])
        assertEquals("0 11", xrefLines[1])
        assertEquals("0000000000 65535 f ", xrefLines[2])
        for (obj in 1..10) {
            val entry = xrefLines[2 + obj]
            assertTrue("Entry $obj should be in use: $entry", entry.endsWith("00000 n "))
            val offset = entry.take(10).toInt()
            assertTrue(
                "Object $obj offset $offset should start with '$obj 0 obj' but was '${text.substring(offset, minOf(offset + 12, text.length))}'",
                text.startsWith("$obj 0 obj\n", offset),
            )
        }
    }

    @Test
    fun pageWithoutTextStillHasImageAndNoTextObject() {
        val out = ByteArrayOutputStream()
        SearchablePdfWriter.write(out, listOf(imagePage(pieces = emptyList())))
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)

        assertTrue(text.contains("/Im0 Do"))
        assertTrue(text.contains("/Count 1"))
        assertFalse(text.contains("\n3 Tr\n"))
        assertFalse(text.contains(" Tj"))
    }

    @Test
    fun textIsScaledIntoItsBoxUsingATextMatrix() {
        val out = ByteArrayOutputStream()
        SearchablePdfWriter.write(
            out,
            listOf(
                imagePage(
                    pieces = listOf(OverlayPiece("Width test", 100f, 200f, 200f, 220f)),
                ),
            ),
        )
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)
        val fontSize = 20f * 0.82f
        val naturalWidth = PdfFontMetrics.measure("Width test", fontSize)
        val expectedA = fontSize * (100f / naturalWidth)
        val expectedY = 200f + 20f * 0.10f
        val matrixLine = Regex("([0-9.]+) 0 0 ([0-9.]+) 100 202 Tm").find(text)
        assertTrue("Expected a Tm line near x=100 / y=202, got:\n${text.takeLast(500)}", matrixLine != null)
        val (a, d) = matrixLine!!.destructured
        assertEquals(expectedA, a.toFloat(), 0.05f)
        assertEquals(fontSize, d.toFloat(), 0.05f)
        assertEquals(expectedY, 202f, 0.001f)
    }

    @Test
    fun encodeForPdfEscapesDelimitersAndLigatures() {
        val encoded = String(SearchablePdfWriter.encodeForPdf("a(b)c\\ ﬁ"), Charsets.ISO_8859_1)
        assertEquals("a\\(b\\)c\\\\ fi", encoded)
    }

    @Test
    fun encodeForPdfUsesWindows1252ForCurlyQuotes() {
        val bytes = SearchablePdfWriter.encodeForPdf("“Hi”")
        assertArrayEquals(
            byteArrayOf(0x93.toByte(), 'H'.code.toByte(), 'i'.code.toByte(), 0x94.toByte()),
            bytes,
        )
        assertEquals("“Hi”", String(bytes, java.nio.charset.Charset.forName("windows-1252")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroPagesIsRejected() {
        SearchablePdfWriter.write(ByteArrayOutputStream(), emptyList())
    }

    @Test
    fun textAndMarkdownExportJoinCleanedPages() {
        val pages = listOf(
            com.pdfixer.app.domain.model.PdfPage(
                index = 1, imagePath = "/tmp/1.jpg", widthPx = 10, heightPx = 10, widthPt = 612f, heightPt = 792f,
                lines = listOf(com.pdfixer.app.domain.model.OcrLine("a", "First page", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f))),
            ),
            com.pdfixer.app.domain.model.PdfPage(
                index = 2, imagePath = "/tmp/2.jpg", widthPx = 10, heightPx = 10, widthPt = 612f, heightPt = 792f,
                lines = listOf(
                    com.pdfixer.app.domain.model.OcrLine("b", "Second page line one", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f)),
                    com.pdfixer.app.domain.model.OcrLine("c", "line two", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.15f, 0.5f, 0.19f)),
                ),
            ),
        )
        val plain = TextExporter.plainText(pages)
        assertEquals("First page\n\n\u000C\n\nSecond page line one\nline two\n", plain)

        val markdown = TextExporter.markdown(pages, "My Document")
        assertTrue("Unexpected markdown: ${markdown.replace("\n", "\\n")}", markdown.startsWith("# My Document\n\n## Page 1\n\nFirst page\n\n"))
        assertTrue(markdown.contains("## Page 2\n\nSecond page line one\nline two\n\n"))
    }

    @Test
    fun previewBuilderShowsChangedPagesAndCount() {
        val pages = listOf(
            com.pdfixer.app.domain.model.PdfPage(
                index = 1, imagePath = "/tmp/1.jpg", widthPx = 10, heightPx = 10, widthPt = 612f, heightPt = 792f,
                lines = listOf(com.pdfixer.app.domain.model.OcrLine("a", "teh cat", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f))),
            ),
            com.pdfixer.app.domain.model.PdfPage(
                index = 2, imagePath = "/tmp/2.jpg", widthPx = 10, heightPx = 10, widthPt = 612f, heightPt = 792f,
                lines = listOf(com.pdfixer.app.domain.model.OcrLine("b", "clean page", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f))),
            ),
        )
        val recipe = com.pdfixer.app.domain.model.RuleRecipe(title = "Fix teh", find = "teh", replacement = "the")
        val preview = PreviewBuilder.forRules(
            pages = pages,
            recipes = listOf(recipe),
            targetIndices = null,
            title = recipe.title,
            explanation = "explanation",
            sourceLabel = "Offline recipe",
        )

        assertEquals(com.pdfixer.app.domain.model.PreviewKind.RULES, preview.kind)
        assertEquals(1, preview.pageChanges.size)
        assertEquals(1, preview.pageChanges[0].pageIndex)
        assertEquals("teh cat", preview.pageChanges[0].before)
        assertEquals("the cat", preview.pageChanges[0].after)
        assertEquals(1, preview.totalReplacements)
        assertEquals(listOf(1, 2), preview.targetPageIndices)
        assertEquals(listOf(recipe), preview.recipes)
    }

    @Test
    fun overlayLayoutUsesPerWordBoxesAndIgnoresStickyPageFallback() {
        val w1 = com.pdfixer.app.domain.model.OcrWord("w1", "Hello", com.pdfixer.app.domain.model.NormalizedBox(0.10f, 0.10f, 0.25f, 0.13f))
        val w2 = com.pdfixer.app.domain.model.OcrWord("w2", "World", com.pdfixer.app.domain.model.NormalizedBox(0.30f, 0.10f, 0.45f, 0.13f))
        val page = com.pdfixer.app.domain.model.PdfPage(
            index = 1,
            imagePath = "/tmp/1.jpg",
            widthPx = 1000,
            heightPx = 1400,
            widthPt = 612f,
            heightPt = 792f,
            lines = listOf(
                com.pdfixer.app.domain.model.OcrLine(
                    id = "l0",
                    text = "Hello World",
                    box = com.pdfixer.app.domain.model.NormalizedBox(0.10f, 0.10f, 0.45f, 0.13f),
                    words = listOf(w1, w2),
                ),
            ),
            layoutFallback = true,
        )

        val plan = OverlayLayout.plan(page)
        assertFalse(plan.usedFallback)
        assertEquals(2, plan.pieces.size)
        assertEquals("Hello", plan.pieces[0].text)
        assertEquals("World", plan.pieces[1].text)
        assertEquals(61.2f, plan.pieces[0].left, 0.1f)
        assertEquals(183.6f, plan.pieces[1].left, 0.1f)
    }
}
