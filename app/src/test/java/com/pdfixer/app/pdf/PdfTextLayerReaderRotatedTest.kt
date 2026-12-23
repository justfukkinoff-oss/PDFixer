package com.pdfixer.app.pdf

import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.engine.OverlayLayout
import com.pdfixer.app.engine.PdfImagePage
import com.pdfixer.app.engine.SearchablePdfWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.sin

/** Rotated export to text-layer read-back tests. */
class PdfTextLayerReaderRotatedTest {

    private val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())

    private fun page(lines: List<OcrLine>) = PdfPage(
        index = 1,
        imagePath = "/tmp/1.jpg",
        widthPx = 1100,
        heightPx = 1400,
        widthPt = 612f,
        heightPt = 792f,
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

    /** Builds one line with word quads along its own tilted baseline. */
    private fun rotatedLine(
        number: Int,
        top: Float,
        degrees: Float,
        words: List<String>,
        left: Float = 0.08f,
        width: Float = 0.72f,
        height: Float = 0.018f,
    ): OcrLine {
        val radians = Math.toRadians(degrees.toDouble())
        val ux = cos(radians).toFloat()
        val uy = sin(radians).toFloat()
        val vx = -uy
        val vy = ux
        fun point(along: Float, down: Float) = NormalizedPoint(
            left + ux * width * along + vx * height * down,
            top + uy * width * along + vy * height * down,
        )
        val lineQuad = NormalizedQuad(point(0f, 0f), point(1f, 0f), point(1f, 1f), point(0f, 1f))
        val count = words.size
        val gap = 0.02f
        val span = (1f - gap * (count - 1)) / count
        val wordModels = words.mapIndexed { index, word ->
            val start = index * (span + gap)
            val end = start + span
            val quad = NormalizedQuad(point(start, 0f), point(end, 0f), point(end, 1f), point(start, 1f))
            OcrWord(word, quad.boundingBox, quad.points())
        }
        return OcrLine(
            id = "p1-l$number",
            text = words.joinToString(" "),
            box = lineQuad.boundingBox,
            words = wordModels,
            cornerPoints = lineQuad.points(),
        )
    }

    @Test
    fun rotatedWordQuadsSurviveExportAndReadBack() {
        val line = rotatedLine(0, top = 0.20f, degrees = 4f, words = listOf("Guilty", "beyond", "doubt"))
        val pdf = export(listOf(page(listOf(line))))
        val pdfText = String(pdf, Charsets.ISO_8859_1)
        // A rotated piece uses six numbers with non-zero off-diagonal terms.
        val tm = Regex("(-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) Tm")
            .find(pdfText)
        assertNotNull("Expected a full six-element Tm in the content stream", tm)
        assertTrue("Expected a negative b term for down-right tilt", tm!!.groupValues[2].toFloat() < 0f)
        assertTrue(tm.groupValues[3].toFloat() > 0f)

        val layer = PdfTextLayerReader.read(pdf)
        assertNotNull(layer)
        val extracted = layer!!.pages.single()
        val readLine = extracted.lines.single()
        assertEquals("Guilty beyond doubt", readLine.text)
        assertEquals(3, readLine.words.size)
        assertEquals(listOf("Guilty", "beyond", "doubt"), readLine.words.map { it.text })
        assertTrue("Line keeps its OCR corners", readLine.hasCorners)
        assertEquals(4f, readLine.rotationDegrees, 0.25f)
        assertTrue(readLine.words.all { it.hasCorners })
        assertEquals(4f, readLine.words[1].rotationDegrees, 0.25f)

        val expectedPdf = CoordinateMapper.normalizedQuadToPdf(line.quad!!, 612f, 792f)
        val readPdf = CoordinateMapper.normalizedQuadToPdf(readLine.quad!!, 612f, 792f)
        // The first word starts at the left edge of the line, so the top-left corner matches.
        assertEquals(expectedPdf.topLeft.x, readPdf.topLeft.x, 1.0f)
        assertEquals(expectedPdf.topLeft.y, readPdf.topLeft.y, 1.0f)
        // Read corners keep the same tilt direction as the exported line.
        val expectedTilt = kotlin.math.atan2(
            expectedPdf.topRight.y - expectedPdf.topLeft.y,
            expectedPdf.topRight.x - expectedPdf.topLeft.x,
        )
        val readTilt = kotlin.math.atan2(
            readPdf.topRight.y - readPdf.topLeft.y,
            readPdf.topRight.x - readPdf.topLeft.x,
        )
        assertEquals(expectedTilt, readTilt, 0.03f)
        assertTrue(readLine.words.all { it.hasCorners })
    }

    @Test
    fun skewedWordsStayGroupedOnOneLineEach() {
        val degrees = 5f
        val lines = (0 until 20).map { index ->
            rotatedLine(
                number = index,
                top = 0.08f + index * 0.035f,
                degrees = degrees,
                words = listOf("alpha", "beta", "gamma", "delta"),
            )
        }
        val pdf = export(listOf(page(lines)))
        val layer = PdfTextLayerReader.read(pdf)
        assertNotNull(layer)
        val extracted = layer!!.pages.single()
        assertEquals("Each skewed row comes back as one line", 20, extracted.lines.size)
        for (line in extracted.lines) {
            assertEquals(4, line.words.size)
            assertTrue(line.hasCorners)
            assertEquals(degrees, line.rotationDegrees, 0.25f)
        }
        assertEquals("alpha beta gamma delta", extracted.lines.first().text)
        assertFalse(extracted.lines.any { it.text.contains("alpha") && it.text != "alpha beta gamma delta" })
    }
}
