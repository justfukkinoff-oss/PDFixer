package com.pdfixer.app.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Makes a smaller JPEG of a flattened page for optional vision AI requests.
 *
 * Memory matters here: a 300 DPI colour page is about 35 MB as ARGB_8888. The
 * page is decoded once with a sample size that lands near [maxDimension] in
 * RGB_565 (2 bytes per pixel), and a second bitmap is only made when the
 * sampled image is still clearly too large. If the phone is low on memory, the
 * encoder retries once at a smaller size instead of failing the request.
 */
object AiImageEncoder {
    const val DEFAULT_MAX_DIMENSION = 1536
    const val DEFAULT_QUALITY = 82
    private const val OOM_RETRY_DIMENSION = 1024
    private const val OOM_RETRY_QUALITY = 70

    fun encodeForAi(
        imagePath: String,
        maxDimension: Int = DEFAULT_MAX_DIMENSION,
        quality: Int = DEFAULT_QUALITY,
    ): ByteArray? {
        encodeOnce(imagePath, maxDimension, quality)?.let { return it }
        // Free the failed attempt's bitmap before a smaller retry.
        runCatching { Runtime.getRuntime().gc() }
        return encodeOnce(
            imagePath = imagePath,
            maxDimension = min(maxDimension, OOM_RETRY_DIMENSION),
            quality = min(quality, OOM_RETRY_QUALITY),
        )
    }

    private fun encodeOnce(imagePath: String, maxDimension: Int, quality: Int): ByteArray? {
        var bitmap: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(imagePath, bounds)
            val originalWidth = bounds.outWidth
            val originalHeight = bounds.outHeight
            if (originalWidth <= 0 || originalHeight <= 0) return null

            // Pick a power-of-two sample size so the long side lands close to
            // maxDimension (for a 3508 px page at 1536 px, sample = 2 gives
            // 1754 px, then the small scale below lands at 1536 px). That avoids
            // decoding the full 35 MB page first.
            val longSide = max(originalWidth, originalHeight)
            var sample = 1
            while (longSide / (sample * 2) >= maxDimension) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                // JPEG output has no alpha, so RGB_565 halves the decode memory.
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(imagePath, options) ?: return null
            bitmap = decoded
            val decodedLong = max(decoded.width, decoded.height)
            val scale = min(1f, maxDimension.toFloat() / decodedLong)
            val finalBitmap = if (scale < 0.85f) {
                val scaled = Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).roundToInt().coerceAtLeast(1),
                    (decoded.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== decoded) {
                    // Drop the larger bitmap before JPEG compression starts.
                    decoded.recycle()
                    bitmap = scaled
                }
                scaled
            } else {
                decoded
            }
            val out = ByteArrayOutputStream(256 * 1024)
            if (!finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
            out.toByteArray()
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        } finally {
            runCatching { bitmap?.recycle() }
        }
    }
}
