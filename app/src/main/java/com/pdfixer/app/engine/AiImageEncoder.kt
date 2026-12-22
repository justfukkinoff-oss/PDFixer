package com.pdfixer.app.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Makes a smaller JPEG of a flattened page for optional vision AI requests. */
object AiImageEncoder {
    fun encodeForAi(imagePath: String, maxDimension: Int = 2048, quality: Int = 85): ByteArray? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(imagePath, bounds)
            val originalWidth = bounds.outWidth
            val originalHeight = bounds.outHeight
            if (originalWidth <= 0 || originalHeight <= 0) return null

            // Keep enough pixels for small print to stay readable, then scale
            // down smoothly to maxDimension. A power-of-two sample size that
            // halves a 250 DPI page leaves ~1375 px, which is too soft for a
            // vision model to check names and numbers.
            val longSide = max(originalWidth, originalHeight)
            var sample = 1
            while (longSide / (sample * 2) >= maxDimension) {
                sample *= 2
            }
            // Photos are sent as JPEG, so RGB_565 halves the decode memory with no visible loss.
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(imagePath, options) ?: return null
            val scale = min(1f, maxDimension.toFloat() / max(decoded.width, decoded.height))
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).roundToInt().coerceAtLeast(1),
                    (decoded.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            try {
                val out = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
                out.toByteArray()
            } finally {
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
            }
        }.getOrNull()
    }
}
