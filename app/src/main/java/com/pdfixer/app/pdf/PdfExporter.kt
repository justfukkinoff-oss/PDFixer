package com.pdfixer.app.pdf

import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.engine.OverlayLayout
import com.pdfixer.app.engine.PdfImagePage
import com.pdfixer.app.engine.SearchablePdfWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Stage 4: writes a brand-new PDF. The flattened page images are the visible
 * pages. Cleaned OCR lines are placed as invisible text by [OverlayLayout], so
 * the new PDF is searchable and selectable.
 */
class PdfExporter {

    /**
     * Streams one page at a time, so a large document does not keep every page
     * bitmap or JPEG in memory at once. Throws [CancellationException] if the
     * calling coroutine is cancelled.
     */
    suspend fun exportPdf(
        pages: List<PdfPage>,
        output: OutputStream,
        onPageWritten: (written: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        if (pages.isEmpty()) throw IOException("There are no pages to export.")
        val job = currentCoroutineContext()[Job]
        SearchablePdfWriter.write(
            output = output,
            pageCount = pages.size,
            pageAt = { position ->
                if (job != null && !job.isActive) throw CancellationException("Export cancelled")
                val page = pages[position]
                val imageFile = File(page.imagePath)
                if (!imageFile.exists()) {
                    throw IOException("The page image for page ${page.index} is missing.")
                }
                val originalJpeg = try {
                    imageFile.readBytes()
                } catch (e: OutOfMemoryError) {
                    throw IOException("Page ${page.index} is too large to export.")
                }
                // Recompress the sharp stored page for export so the file stays small.
                // If compression fails, the original page image is still valid.
                val compressed = try {
                    PdfImageCompressor.compress(originalJpeg)
                } catch (e: Exception) {
                    null
                }
                val jpeg = compressed?.bytes ?: originalJpeg
                val imageWidth = compressed?.widthPx ?: page.widthPx
                val imageHeight = compressed?.heightPx ?: page.heightPx
                val plan = OverlayLayout.plan(page)
                onPageWritten(position + 1, pages.size)
                PdfImagePage(
                    jpegBytes = jpeg,
                    imageWidthPx = imageWidth,
                    imageHeightPx = imageHeight,
                    widthPt = page.widthPt,
                    heightPt = page.heightPt,
                    pieces = plan.pieces,
                )
            },
        )
    }
}
