package com.pdfixer.app.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** One page image after export compression. */
data class CompressedPageImage(
    val bytes: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
)

/**
 * Re-encodes flattened page JPEGs for export.
 *
 * Raster pages are stored sharp (200-300 DPI, JPEG 94) for OCR and preview.
 * Export embeds the same visual page at a small size and low JPEG quality so
 * large case files stay easy to upload. Tools read the invisible text layer;
 * the page image is only for reading on screen, and a sharper copy can be
 * made later from the page if needed. The invisible text layer keeps its
 * normalized boxes, so it still lines up after the image is scaled.
 */
object PdfImageCompressor {

    /** Longest side of an exported page image. 1100 px stays readable and small. */
    const val MAX_LONG_SIDE_PX = 1100

    /** JPEG quality for exported page images. */
    const val JPEG_QUALITY = 50

    /** Decode bound before scaling, so huge pages never decode at full size. */
    private const val MAX_DECODE_LONG_SIDE_PX = MAX_LONG_SIDE_PX * 2

    /** Target image size that fits [maxLongSide], keeping the aspect ratio. */
    fun targetSize(width: Int, height: Int, maxLongSide: Int = MAX_LONG_SIDE_PX): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxLongSide <= 0) return 1 to 1
        val longSide = max(width, height)
        if (longSide <= maxLongSide) return width to height
        val scale = maxLongSide.toFloat() / longSide
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }

    /**
     * Returns a smaller JPEG for [jpeg], or null when the image cannot be
     * decoded or the result would not be smaller than the original bytes.
     */
    fun compress(jpeg: ByteArray): CompressedPageImage? {
        if (jpeg.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val sourceWidth = bounds.outWidth
        val sourceHeight = bounds.outHeight
        if (sourceWidth <= 0 || sourceHeight <= 0) return null

        var sample = 1
        val sourceLong = max(sourceWidth, sourceHeight)
        while (sourceLong / sample > MAX_DECODE_LONG_SIDE_PX) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            // JPEG has no alpha. RGB_565 halves decode memory.
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } catch (e: OutOfMemoryError) {
            null
        } ?: return null

        var scaled: Bitmap? = null
        try {
            val (targetWidth, targetHeight) = targetSize(decoded.width, decoded.height)
            val drawable = if (decoded.width != targetWidth || decoded.height != targetHeight) {
                Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true).also { scaled = it }
            } else {
                decoded
            }
            val out = ByteArrayOutputStream()
            val ok = try {
                drawable.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            } catch (e: OutOfMemoryError) {
                false
            }
            if (!ok) return null
            val bytes = out.toByteArray()
            if (bytes.size >= jpeg.size) return null
            return CompressedPageImage(
                bytes = bytes,
                widthPx = drawable.width,
                heightPx = drawable.height,
            )
        } catch (e: OutOfMemoryError) {
            return null
        } finally {
            if (scaled != null && scaled !== decoded) scaled.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }
}
