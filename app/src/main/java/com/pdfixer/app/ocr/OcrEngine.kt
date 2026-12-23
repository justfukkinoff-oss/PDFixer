package com.pdfixer.app.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrSegment
import com.pdfixer.app.domain.model.OcrWord
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pluggable on-device OCR contract.
 *
 * The default implementation is ML Kit. To swap in Tesseract, implement this
 * interface with a Tesseract engine and return [OcrLine] values whose boxes are
 * normalized to 0..1 from the bitmap's top-left corner. Nothing else in the
 * pipeline changes.
 */
interface OcrEngine {
    /**
     * Reads the text in [bitmap] for the page with [pageIndex].
     * Throws [java.util.concurrent.CancellationException] if the work is cancelled.
     */
    suspend fun recognize(bitmap: Bitmap, pageIndex: Int): List<OcrLine>

    /** Releases native resources. */
    fun close() {}
}

/** On-device ML Kit text recognition (bundled Latin model, no network needed). */
class MlKitOcrEngine : OcrEngine {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun recognize(bitmap: Bitmap, pageIndex: Int): List<OcrLine> =
        suspendCancellableCoroutine { continuation ->
            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (!continuation.isActive) return@addOnSuccessListener
                    continuation.resume(extractLines(result.textBlocks, bitmap, pageIndex))
                }
                .addOnFailureListener { error ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            java.io.IOException("Text recognition failed: ${error.message ?: "unknown error"}", error),
                        )
                    }
                }
                .addOnCanceledListener {
                    if (continuation.isActive) {
                        continuation.resumeWithException(java.util.concurrent.CancellationException("Text recognition cancelled"))
                    }
                }
        }

    private fun extractLines(blocks: List<com.google.mlkit.vision.text.Text.TextBlock>, bitmap: Bitmap, pageIndex: Int): List<OcrLine> {
        val raw = ArrayList<OcrLine>()
        var lineNumber = 0
        for (block in blocks) {
            for (line in block.lines) {
                val text = line.text.trim()
                if (text.isEmpty()) continue
                val rect: Rect = line.boundingBox ?: continue
                val box = CoordinateMapper.pixelBoxToNormalized(
                    leftPx = rect.left,
                    topPx = rect.top,
                    rightPx = rect.right,
                    bottomPx = rect.bottom,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                )
                val lineId = "p$pageIndex-l$lineNumber"
                val words = ArrayList<OcrWord>(line.elements.size)
                var wordIndex = 0
                for (element in line.elements) {
                    val wordText = element.text.trim()
                    if (wordText.isEmpty()) continue
                    val elementRect = element.boundingBox ?: continue
                    val wordBox = CoordinateMapper.pixelBoxToNormalized(
                        leftPx = elementRect.left,
                        topPx = elementRect.top,
                        rightPx = elementRect.right,
                        bottomPx = elementRect.bottom,
                        bitmapWidth = bitmap.width,
                        bitmapHeight = bitmap.height,
                    )
                    // com.google.mlkit:text-recognition:16.0.1 exposes Element.confidence (Float in 0..1).
                    val conf = element.confidence.takeIf { it.isFinite() && it in 0f..1f }
                    words += OcrWord(
                        id = "$lineId-w${wordIndex++}",
                        text = wordText,
                        box = wordBox,
                        confidence = conf,
                    )
                }
                val segment = OcrSegment(
                    id = "$lineId-s0",
                    text = text,
                    box = box,
                    words = words,
                )
                raw += OcrLine(
                    id = lineId,
                    text = text,
                    box = box,
                    words = words,
                    segments = listOf(segment),
                )
                lineNumber += 1
            }
        }
        // ML Kit often returns a left column of line numbers as its own block.
        // Merge fragments on the same visual row so numbers stay with their text.
        return OcrLineMerger.merge(raw, pageIndex)
    }

    override fun close() {
        recognizer.close()
    }
}
