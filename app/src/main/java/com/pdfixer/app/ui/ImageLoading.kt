package com.pdfixer.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Loads a sampled, low-memory (RGB_565) page image off the main thread and
 * recycles it as soon as the page leaves composition. Preview pages no longer
 * stay in memory after the preview closes.
 */
@Composable
fun rememberPageBitmap(path: String, maxDimension: Int = 1600): ImageBitmap? {
    val holder = remember(path, maxDimension) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path, maxDimension) {
        val bitmap = withContext(Dispatchers.IO) {
            val decoded = decodeSampledBitmap(path, maxDimension)
            if (!currentCoroutineContext().isActive) {
                decoded?.recycle()
                null
            } else {
                decoded
            }
        }
        if (bitmap != null) holder.value = bitmap
    }
    DisposableEffect(path, maxDimension) {
        onDispose {
            holder.value?.recycle()
            holder.value = null
        }
    }
    val bitmap by holder
    val current = bitmap ?: return null
    return remember(current) { current.asImageBitmap() }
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
            // RGB_565 uses half the memory of ARGB_8888. Page images are opaque.
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(path, options)
    }.getOrNull()
}
