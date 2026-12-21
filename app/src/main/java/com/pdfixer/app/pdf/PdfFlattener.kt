package com.pdfixer.app.pdf

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.ocr.OcrImageOps
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

data class RasterPage(
    val index: Int,
    val imagePath: String,
    val widthPx: Int,
    val heightPx: Int,
    val widthPt: Float,
    val heightPt: Float,
)

/**
 * Stage 1: copies the user's PDF into private storage and rasterizes every page.
 * The original document is only read, never written.
 */
class PdfFlattener(private val contentResolver: ContentResolver) {

    /** Copies a SAF URI into a private file. Returns the display name when known. */
    fun copySource(uri: Uri, destination: File, fallbackName: String): String {
        destination.parentFile?.mkdirs()
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("PDFixer could not open that file.")
        input.use { source ->
            FileOutputStream(destination).use { target -> source.copyTo(target) }
        }
        if (destination.length() == 0L) throw IOException("That file is empty.")
        return queryDisplayName(uri) ?: fallbackName
    }

    fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    fun pageCount(sourceFile: File): Int {
        val descriptor = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (e: Exception) {
            descriptor.close()
            throw IOException("This PDF is damaged or password protected. PDFixer cannot open it.", e)
        }
        try {
            val count = renderer.pageCount
            if (count <= 0) throw IOException("This PDF has no pages.")
            return count
        } finally {
            renderer.close()
            descriptor.close()
        }
    }

    /** Blocking rasterization. Call from Dispatchers.IO. Checks coroutine cancellation per page. */
    suspend fun rasterize(
        sourceFile: File,
        outputDir: File,
        dpi: Int,
        totalPages: Int,
        onPageRendered: (RasterPage) -> Unit,
    ): List<RasterPage> {
        outputDir.mkdirs()
        val safeDpi = dpi.coerceIn(200, 300)
        val descriptor = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (e: Exception) {
            descriptor.close()
            throw IOException("This PDF is damaged or password protected. PDFixer cannot open it.", e)
        }
        val pages = ArrayList<RasterPage>(totalPages)
        try {
            for (index in 0 until renderer.pageCount) {
                currentCoroutineContext().ensureActive()
                val page = renderer.openPage(index)
                try {
                    val (width, height) = CoordinateMapper.bitmapSizeForOcr(page.width.toFloat(), page.height.toFloat(), safeDpi)
                    val bitmap = try {
                        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    } catch (e: OutOfMemoryError) {
                        throw IOException(
                            "Page ${index + 1} is too large to flatten at $safeDpi DPI. Try a lower DPI on the home screen.",
                        )
                    }
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        if (OcrImageOps.isMostlyBlank(bitmap)) {
                            // Some pages render empty in display mode. Print mode is a safe second try.
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        }
                        currentCoroutineContext().ensureActive()
                        val file = File(outputDir, String.format(Locale.US, "page_%03d.jpg", index + 1))
                        FileOutputStream(file).use { out ->
                            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out)) {
                                throw IOException("Could not save page ${index + 1}.")
                            }
                        }
                        val raster = RasterPage(
                            index = index + 1,
                            imagePath = file.absolutePath,
                            widthPx = width,
                            heightPx = height,
                            widthPt = page.width.toFloat(),
                            heightPt = page.height.toFloat(),
                        )
                        pages += raster
                        onPageRendered(raster)
                    } finally {
                        bitmap.recycle()
                    }
                } finally {
                    page.close()
                }
            }
        } finally {
            renderer.close()
            descriptor.close()
        }
        return pages
    }
}
