package com.pdfixer.app.domain.model

import com.pdfixer.app.engine.PdfFontMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Tests for skewed-scan corner geometry, rotation helpers, and rotated PDF text matrices. */
class RotatedGeometryTest {

    private fun rotatedQuad(left: Float, top: Float, width: Float, height: Float, degrees: Float): NormalizedQuad {
        val radians = Math.toRadians(degrees.toDouble())
        val cos = cos(radians).toFloat()
        val sin = sin(radians).toFloat()
        val topLeft = NormalizedPoint(left, top)
        val topRight = NormalizedPoint(left + width * cos, top + width * sin)
        // Image-space down normal for a baseline that tilts down to the right.
        val downX = -sin
        val downY = cos
        val bottomLeft = NormalizedPoint(left + height * downX, top + height * downY)
        val bottomRight = NormalizedPoint(topRight.x + height * downX, topRight.y + height * downY)
        return NormalizedQuad(topLeft, topRight, bottomRight, bottomLeft)
    }

    @Test
    fun quadRotationUsesTheTopEdgeAndStaysInsideThePolygon() {
        val quad = rotatedQuad(left = 0.10f, top = 0.20f, width = 0.40f, height = 0.02f, degrees = 6f)

        assertTrue(quad.isUsable())
        assertEquals(Math.toRadians(6.0).toFloat(), quad.rotationRadians, 0.0002f)
        assertEquals(6f, quad.rotationDegrees, 0.02f)

        val center = NormalizedPoint(
            (quad.topLeft.x + quad.bottomRight.x) / 2f,
            (quad.topLeft.y + quad.bottomRight.y) / 2f,
        )
        assertTrue("Center is inside the rotated quad", quad.contains(center.x, center.y))

        // The axis-aligned top-right corner is above the tilted top edge, so it is outside.
        assertFalse(quad.contains(0.50f, 0.20f))
        assertTrue("The box bounds still cover the quad", quad.boundingBox.isUsable())
    }

    @Test
    fun lineAndWordExposeCornerPointsAndRotationHelpers() {
        val quad = rotatedQuad(left = 0.12f, top = 0.30f, width = 0.50f, height = 0.022f, degrees = -3.5f)
        val word = OcrWord("Guilty", NormalizedBox(0.12f, 0.30f, 0.30f, 0.322f), quad.points())
        val line = OcrLine(
            id = "p1-l0",
            text = "Guilty as charged",
            box = NormalizedBox(0.12f, 0.30f, 0.62f, 0.322f),
            words = listOf(word),
            cornerPoints = quad.points(),
        )

        assertTrue(line.hasCorners)
        assertTrue(word.hasCorners)
        assertEquals(-3.5f, line.rotationDegrees, 0.02f)
        assertEquals(-3.5f, word.rotationDegrees, 0.02f)
        assertEquals(quad, line.anchorQuad())
        assertEquals(quad.rotationRadians, line.anchorQuad()!!.rotationRadians, 0.0001f)
    }

    @Test
    fun pixelCornerPointsNormalizeAgainstTheBitmapSize() {
        val point = CoordinateMapper.pixelPointToNormalized(510f, 660f, bitmapWidth = 2550, bitmapHeight = 3300)
        assertEquals(0.2f, point.x, 0.0001f)
        assertEquals(0.2f, point.y, 0.0001f)

        // Bad bitmap sizes never divide by zero.
        assertEquals(NormalizedPoint(0f, 0f), CoordinateMapper.pixelPointToNormalized(10f, 10f, 0, 0))
    }

    @Test
    fun normalizedQuadMapsToPdfPointsWithABottomLeftOrigin() {
        val box = normalizedQuadFromBox(NormalizedBox(0.1f, 0.1f, 0.5f, 0.2f))!!
        val pdf = CoordinateMapper.normalizedQuadToPdf(box, pageWidthPt = 612f, pageHeightPt = 792f)

        assertEquals(61.2f, pdf.topLeft.x, 0.01f)
        assertEquals(712.8f, pdf.topLeft.y, 0.01f)
        assertEquals(306f, pdf.topRight.x, 0.01f)
        assertEquals(712.8f, pdf.topRight.y, 0.01f)
        assertEquals(633.6f, pdf.bottomLeft.y, 0.01f)
        assertEquals(244.8f, pdf.bounds().width, 0.01f)
        assertEquals(79.2f, pdf.bounds().height, 0.01f)
    }

    @Test
    fun textMatrixFollowsTheSkewAndSignMatchesPdfCounterClockwiseRotation() {
        val quad = rotatedQuad(left = 0.10f, top = 0.20f, width = 0.30f, height = 0.025f, degrees = 5f)
        val pdfQuad = CoordinateMapper.normalizedQuadToPdf(quad, 612f, 792f)
        val text = "There was insufficient"
        val advance = PdfFontMetrics.measure(text, 1f)
        val placement = CoordinateMapper.textMatrixForPdfQuad(pdfQuad, advance)
        assertNotNull(placement)
        val m = placement!!.matrix

        // Baseline vector (a, b) follows the PDF top edge (TL to TR).
        val topX = pdfQuad.topRight.x - pdfQuad.topLeft.x
        val topY = pdfQuad.topRight.y - pdfQuad.topLeft.y
        val width = hypot(topX, topY)
        val baselineLength = hypot(m.a, m.b)
        assertEquals(topX / width, m.a / baselineLength, 0.0005f)
        assertEquals(topY / width, m.b / baselineLength, 0.0005f)
        // Image tilt down to the right is a negative slope in PDF space.
        assertTrue("PDF baseline should go down to the right", m.b < 0f)
        assertEquals(kotlin.math.atan2(topY, topX), kotlin.math.atan2(m.b, m.a), 0.001f)

        // Up vector (c, d) is the TL - BL edge and is perpendicular to the baseline.
        val upX = pdfQuad.topLeft.x - pdfQuad.bottomLeft.x
        val upY = pdfQuad.topLeft.y - pdfQuad.bottomLeft.y
        val height = hypot(upX, upY)
        val upLength = hypot(m.c, m.d)
        assertEquals(upX / height, m.c / upLength, 0.0005f)
        assertEquals(upY / height, m.d / upLength, 0.0005f)

        // The baseline origin sits 10% above the bottom edge, like the axis-aligned writer.
        assertEquals(pdfQuad.bottomLeft.x + 0.10f * upX, m.e, 0.02f)
        assertEquals(pdfQuad.bottomLeft.y + 0.10f * upY, m.f, 0.02f)

        // The rendered text fits the physical box width unless the 1.6x max clamp applies.
        val fontSize = maxOf(1.5f, height * 0.82f)
        val expectedHorizontal = (width / (advance * fontSize)).coerceIn(0.001f, 1.6f)
        val renderedWidth = advance * baselineLength
        assertEquals(fontSize * expectedHorizontal, baselineLength, 0.05f)
        assertTrue("Text never runs past the box width", renderedWidth <= width + 0.2f)

        // The top of the glyph cell lands on the top edge of the box.
        val topOffsetScale = 0.90f / 0.82f
        assertEquals(
            pdfQuad.topLeft.x,
            m.e + m.c * topOffsetScale,
            0.05f,
        )
        assertEquals(
            pdfQuad.topLeft.y,
            m.f + m.d * topOffsetScale,
            0.05f,
        )
    }

    @Test
    fun textMatrixIsNullForEmptyTextOrFoldedQuads() {
        val quad = CoordinateMapper.normalizedQuadToPdf(
            rotatedQuad(0.1f, 0.2f, 0.2f, 0.02f, 0f),
            612f,
            792f,
        )
        assertEquals(null, CoordinateMapper.textMatrixForPdfQuad(quad, 0f))
        // A mirrored quad (top edge points left) is not a valid text anchor.
        val folded = PdfQuad(
            topLeft = PdfPoint(200f, 200f),
            topRight = PdfPoint(100f, 200f),
            bottomRight = PdfPoint(100f, 100f),
            bottomLeft = PdfPoint(200f, 100f),
        )
        assertEquals(null, CoordinateMapper.textMatrixForPdfQuad(folded, 5f))
    }
}
