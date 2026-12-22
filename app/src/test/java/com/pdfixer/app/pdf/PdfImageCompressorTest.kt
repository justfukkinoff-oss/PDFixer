package com.pdfixer.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfImageCompressorTest {

    @Test
    fun targetSizeCapsTheLongSideAndKeepsTheAspectRatio() {
        val (width, height) = PdfImageCompressor.targetSize(2550, 3300)

        assertEquals(PdfImageCompressor.MAX_LONG_SIDE_PX, height)
        assertEquals(850, width)
        assertEquals(2550f / 3300f, width.toFloat() / height.toFloat(), 0.002f)
    }

    @Test
    fun targetSizeLeavesSmallImagesAlone() {
        assertEquals(800 to 1000, PdfImageCompressor.targetSize(800, 1000))
        assertEquals(850 to 1100, PdfImageCompressor.targetSize(850, 1100))
    }

    @Test
    fun targetSizeHandlesLandscapeAndZeroSizes() {
        assertEquals(1100 to 850, PdfImageCompressor.targetSize(3300, 2550))
        assertEquals(1 to 1, PdfImageCompressor.targetSize(0, 0))
        assertEquals(1 to 1, PdfImageCompressor.targetSize(100, 100, 0))
    }

    @Test
    fun compressionConstantsKeepExportedPagesSmall() {
        assertEquals(1100, PdfImageCompressor.MAX_LONG_SIDE_PX)
        assertEquals(50, PdfImageCompressor.JPEG_QUALITY)
    }
}
