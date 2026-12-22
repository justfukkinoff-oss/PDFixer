package com.pdfixer.app.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/**
 * Bitmap helpers for the OCR pipeline.
 *
 * A page is checked for ink before OCR. Pages that look faded or very light
 * get a grayscale and contrast pass, and a page that returns no text gets one
 * upscaled retry. This raises text recognition accuracy on scans without any
 * network call.
 */
object OcrImageOps {

    /** Fraction of sampled pixels that are dark enough to be ink. */
    fun darkPixelRatio(bitmap: Bitmap): Float {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return 0f
        val stepX = maxOf(1, width / SAMPLE_COLS)
        val stepY = maxOf(1, height / SAMPLE_ROWS)
        var dark = 0
        var total = 0
        var y = stepY / 2
        while (y < height) {
            var x = stepX / 2
            while (x < width) {
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val luma = (r * 299 + g * 587 + b * 114) / 1000
                if (luma < INK_LUMA) dark++
                total++
                x += stepX
            }
            y += stepY
        }
        return if (total == 0) 0f else dark.toFloat() / total
    }

    /** True when the page has almost no ink, so it is a real blank page and needs no OCR retry. */
    fun isMostlyBlank(bitmap: Bitmap): Boolean = darkPixelRatio(bitmap) < BLANK_RATIO

    /** Grayscale + contrast copy. Helps faded scans, thin fonts, and light gray text. */
    fun enhanceForOcr(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val gray = ColorMatrix().apply { setSaturation(0f) }
        val contrast = 1.6f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val matrix = ColorMatrix().apply {
            set(gray)
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(matrix) }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return out
    }

    /** Scaled copy with smooth filtering, or null when it would be too large. */
    fun upscale(source: Bitmap, factor: Float): Bitmap? {
        val width = (source.width * factor).toInt()
        val height = (source.height * factor).toInt()
        if (width <= 0 || height <= 0) return null
        if (width.toLong() * height.toLong() > MAX_OUTPUT_PIXELS) return null
        return Bitmap.createScaledBitmap(source, width, height, true)
    }

    private const val SAMPLE_COLS = 80
    private const val SAMPLE_ROWS = 100
    private const val INK_LUMA = 190
    private const val BLANK_RATIO = 0.0025f
    private const val MAX_OUTPUT_PIXELS = 12_000_000L
}
