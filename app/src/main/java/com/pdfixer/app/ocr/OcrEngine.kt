package com.pdfixer.app.ocr

import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.normalizedQuadFromPoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.max
import kotlin.math.min

/**
 * Result for one page. [wasBlank] means the page image has no ink, so an empty
 * [lines] list is expected. [passes] is the number of OCR passes that ran.
 */
data class OcrPageResult(
    val lines: List<OcrLine>,
    val wasBlank: Boolean,
    val passes: Int,
)

/**
 * Pluggable on-device OCR contract.
 *
 * The default implementation is ML Kit. To swap in another engine, implement
 * this interface and return [OcrLine] values whose boxes are normalized to
 * 0..1 from the bitmap's top-left corner. Nothing else in the pipeline changes.
 */
interface OcrEngine {
    /**
     * Reads the text in [bitmap] for the page with [pageIndex].
     * Throws [java.util.concurrent.CancellationException] if the work is cancelled.
     */
    suspend fun recognize(bitmap: Bitmap, pageIndex: Int): OcrPageResult

    /** Releases native resources. */
    fun close() {}
}

/**
 * On-device ML Kit text recognition (bundled Latin model, no network needed).
 *
 * Improvements over the old listener bridge:
 * - The ML Kit task is awaited on an IO thread with a timeout, so it never
 *   depends on the main thread looper. This fixes pages that came back empty
 *   when the UI thread was busy.
 * - A failed or stuck recognizer is recreated and the page is tried again.
 * - A non-blank page that returns no text is retried with a grayscale contrast
 *   pass and then with a 1.5x upscale. The best result wins.
 * - Line boxes fall back to the union of word boxes when ML Kit gives no line
 *   box, so every readable line keeps a usable box for search and highlight.
 */
class MlKitOcrEngine : OcrEngine {

    // Created on first use and released after each import, so the OCR model does
    // not stay in memory while the editor is open.
    private var recognizer: TextRecognizer? = null

    override suspend fun recognize(bitmap: Bitmap, pageIndex: Int): OcrPageResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (OcrImageOps.isMostlyBlank(bitmap)) {
            return@withContext OcrPageResult(emptyList(), wasBlank = true, passes = 0)
        }
        var passes = 0

        fun attempt(image: Bitmap): List<OcrLine> {
            passes += 1
            return try {
                recognizeOnce(image, pageIndex)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // One fresh recognizer retry covers a closed or stuck ML Kit client.
                resetRecognizer()
                passes += 1
                try {
                    recognizeOnce(image, pageIndex)
                } catch (again: CancellationException) {
                    throw again
                } catch (again: IOException) {
                    emptyList()
                }
            }
        }

        var best = attempt(bitmap)
        if (best.isNotEmpty()) return@withContext OcrPageResult(best, wasBlank = false, passes = passes)
        currentCoroutineContext().ensureActive()

        val enhanced = try {
            OcrImageOps.enhanceForOcr(bitmap)
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
        val base = enhanced ?: bitmap
        try {
            best = attempt(base)
            if (best.isNotEmpty()) return@withContext OcrPageResult(best, wasBlank = false, passes = passes)
            currentCoroutineContext().ensureActive()

            var upscaled: Bitmap? = null
            if (base.width.toLong() * base.height.toLong() <= MAX_UPSCALE_SOURCE_PIXELS) {
                upscaled = try {
                    OcrImageOps.upscale(base, UPSCALE_FACTOR)
                } catch (e: OutOfMemoryError) {
                    null
                } catch (e: Exception) {
                    null
                }
            }
            if (upscaled != null && upscaled !== base) {
                try {
                    best = attempt(upscaled)
                } finally {
                    upscaled.recycle()
                }
            }
        } finally {
            if (enhanced != null) enhanced.recycle()
        }
        OcrPageResult(best, wasBlank = false, passes = passes)
    }

    @Synchronized
    private fun recognizeOnce(bitmap: Bitmap, pageIndex: Int): List<OcrLine> {
        val client = recognizer ?: newRecognizer().also { recognizer = it }
        val image = InputImage.fromBitmap(bitmap, 0)
        val task = client.process(image)
        val result = try {
            Tasks.await(task, OCR_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            throw IOException("Text recognition timed out on page $pageIndex.", e)
        } catch (e: ExecutionException) {
            throw IOException(
                "Text recognition failed on page $pageIndex: ${e.cause?.message ?: e.message ?: "unknown error"}",
                e,
            )
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("Text recognition cancelled")
        }
        return extractLines(result.textBlocks, bitmap, pageIndex)
    }

    private fun extractLines(blocks: List<Text.TextBlock>, bitmap: Bitmap, pageIndex: Int): List<OcrLine> {
        val raw = ArrayList<OcrLine>()
        var lineNumber = 0
        for (block in blocks) {
            for (line in block.lines) {
                val text = line.text.trim()
                if (text.isEmpty()) continue
                // ML Kit gives four corners clockwise from top-left. They keep
                // the true tilt of a skewed scan, unlike the axis-aligned box.
                val lineCorners = normalizedCorners(line.cornerPoints, bitmap)
                val rect = line.boundingBox
                    ?: unionOf(line.elements.mapNotNull { it.boundingBox })
                    ?: cornerBounds(line.cornerPoints)
                    ?: continue
                if (rect.width() <= 0 || rect.height() <= 0) continue
                val box = CoordinateMapper.pixelBoxToNormalized(
                    leftPx = rect.left,
                    topPx = rect.top,
                    rightPx = rect.right,
                    bottomPx = rect.bottom,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                )
                if (!box.isUsable()) continue
                val words = line.elements.mapNotNull { element ->
                    val wordText = element.text.trim()
                    if (wordText.isEmpty()) return@mapNotNull null
                    val wordCorners = normalizedCorners(element.cornerPoints, bitmap)
                    val wordRect = element.boundingBox ?: cornerBounds(element.cornerPoints) ?: return@mapNotNull null
                    if (wordRect.width() <= 0 || wordRect.height() <= 0) return@mapNotNull null
                    val wordBox = CoordinateMapper.pixelBoxToNormalized(
                        leftPx = wordRect.left,
                        topPx = wordRect.top,
                        rightPx = wordRect.right,
                        bottomPx = wordRect.bottom,
                        bitmapWidth = bitmap.width,
                        bitmapHeight = bitmap.height,
                    )
                    if (!wordBox.isUsable()) {
                        null
                    } else {
                        OcrWord(text = wordText, box = wordBox, cornerPoints = wordCorners)
                    }
                }
                raw += OcrLine(
                    id = "p$pageIndex-l${lineNumber++}",
                    text = text,
                    box = box,
                    words = words,
                    cornerPoints = lineCorners,
                )
            }
        }
        // ML Kit often returns a left column of line numbers as its own block.
        // Merge fragments on the same visual row so numbers stay with their text.
        return OcrLineMerger.merge(raw, pageIndex)
    }

    private fun unionOf(rects: List<Rect>): Rect? {
        if (rects.isEmpty()) return null
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = Int.MIN_VALUE
        var bottom = Int.MIN_VALUE
        for (rect in rects) {
            left = min(left, rect.left)
            top = min(top, rect.top)
            right = max(right, rect.right)
            bottom = max(bottom, rect.bottom)
        }
        return if (right > left && bottom > top) Rect(left, top, right, bottom) else null
    }

    /** Normalizes ML Kit's four pixel corners, or returns empty when they are not usable. */
    private fun normalizedCorners(points: Array<Point>?, bitmap: Bitmap): List<NormalizedPoint> {
        if (points == null || points.size != 4) return emptyList()
        val normalized = points.map { point ->
            CoordinateMapper.pixelPointToNormalized(
                xPx = point.x.toFloat(),
                yPx = point.y.toFloat(),
                bitmapWidth = bitmap.width,
                bitmapHeight = bitmap.height,
            )
        }
        return if (normalizedQuadFromPoints(normalized) != null) normalized else emptyList()
    }

    private fun cornerBounds(points: Array<Point>?): Rect? {
        if (points == null || points.isEmpty()) return null
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = Int.MIN_VALUE
        var bottom = Int.MIN_VALUE
        for (point in points) {
            left = min(left, point.x)
            top = min(top, point.y)
            right = max(right, point.x)
            bottom = max(bottom, point.y)
        }
        return if (right > left && bottom > top) Rect(left, top, right, bottom) else null
    }

    private fun newRecognizer(): TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    @Synchronized
    private fun resetRecognizer() {
        runCatching { recognizer?.close() }
        recognizer = newRecognizer()
    }

    @Synchronized
    override fun close() {
        runCatching { recognizer?.close() }
        recognizer = null
    }

    private companion object {
        const val OCR_TIMEOUT_SECONDS = 90L
        const val UPSCALE_FACTOR = 1.5f
        // Only upscale small, low-DPI pages. A 300 DPI page would become an
        // ~80 MB bitmap, which risks an out-of-memory crash on low-RAM phones.
        const val MAX_UPSCALE_SOURCE_PIXELS = 5_000_000L
    }
}
