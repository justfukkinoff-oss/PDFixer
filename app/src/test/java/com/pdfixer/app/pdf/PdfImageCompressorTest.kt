package com.pdfixer.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfImageCompressorTest {

    @Test
    fun targetSizeCapsTheLongSideAndKeepsTheAspectRatio() {
        val (width, height) = PdfImageCompressor.targetSize(2550, 3300)

        assertEquals(PdfImageCompressor.MAX_LONG_SIDE_PX, height)
        assertEquals(1314, width)
        assertEquals(2550f / 3300f, width.toFloat() / height.toFloat(), 0.002f)
    }

    @Test
    fun targetSizeLeavesSmallImagesAlone() {
        assertEquals(1000 to 1400, PdfImageCompressor.targetSize(1000, 1400))
        assertEquals(1300 to 1700, PdfImageCompressor.targetSize(1300, 1700))
    }

    @Test
    fun targetSizeHandlesLandscapeAndZeroSizes() {
        assertEquals(1700 to 1314, PdfImageCompressor.targetSize(3300, 2550))
        assertEquals(1 to 1, PdfImageCompressor.targetSize(0, 0))
        assertEquals(1 to 1, PdfImageCompressor.targetSize(100, 100, 0))
    }

    @Test
    fun compressionConstantsKeepExportedPagesSmall() {
        assertEquals(1700, PdfImageCompressor.MAX_LONG_SIDE_PX)
        assertEquals(76, PdfImageCompressor.JPEG_QUALITY)
    }
}
