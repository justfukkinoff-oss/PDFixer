package com.pdfixer.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Loads a sampled page image off the main thread and recycles it when it leaves composition. */
@Composable
fun rememberPageBitmap(path: String, maxDimension: Int = 1600): ImageBitmap? {
    val image by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = maxDimension) {
        value = withContext(Dispatchers.IO) { decodeSampledBitmap(path, maxDimension)?.asImageBitmap() }
    }
    return image
}

private fun decodeSampledBitmap(path: String, maxDimension: Int): Bitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(path, options)
    }.getOrNull()
}
